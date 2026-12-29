package com.kifaa.finance.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;

/** Formules de l'instruction technique, vérifiées à la main sur des cas chiffrés. */
class FinancialFormulasTest {

    private static final RoundingMode R = RoundingMode.HALF_UP;

    // ---------------------------------------------------------------- dépôt

    @Test
    void depositCreditsSdWithAmountAndSpWithNetAfterProvider() {
        var d = FinancialFormulas.deposit(0, 0, 100_000, 98_250);
        assertThat(d.sdAfter()).isEqualTo(100_000);
        assertThat(d.spAfter()).isEqualTo(98_250);
        assertThat(d.providerFee()).isEqualTo(1_750);
        assertThat(d.cp()).isZero();
        var again = FinancialFormulas.deposit(100_000, 98_250, 10_000, 10_000);
        assertThat(again.sdAfter()).isEqualTo(110_000);
        assertThat(again.spAfter()).isEqualTo(108_250);
        assertThatThrownBy(() -> FinancialFormulas.deposit(0, 0, 1_000, 1_001)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- retrait

    @Test
    void withdrawalOf3000ByAClientTakes2PercentForKifaaThenTheSasPayFee() {
        // client / fournisseur : 2 % de 3 000 = 60 ; SasPay reçoit 2 940 et y prélève (ex.) 60 ; le client reçoit 2 880
        var w = FinancialFormulas.withdrawal(10_000, 3_000, FinancialFormulas.WITHDRAWAL_RATE_INDIVIDUAL, 60, R);
        assertThat(w.refused()).isFalse();
        assertThat(w.commission()).isEqualTo(60);
        assertThat(w.sentAmount()).isEqualTo(2_940);
        assertThat(w.received()).isEqualTo(2_880);
        assertThat(w.received()).isLessThan(w.mp());
        assertThat(w.sdAfter()).isEqualTo(7_000); // seul le montant saisi est débité
    }

    @Test
    void withdrawalByABusinessTakes1Percent() {
        var w = FinancialFormulas.withdrawal(50_000, 20_000, FinancialFormulas.WITHDRAWAL_RATE_BUSINESS, 350, R);
        assertThat(w.commission()).isEqualTo(200);
        assertThat(w.sentAmount()).isEqualTo(19_800);
        assertThat(w.received()).isEqualTo(19_450);
        assertThat(w.sdAfter()).isEqualTo(30_000);
    }

    @Test
    void withdrawalOfTheWholeBalanceIsAllowedButNeverMore() {
        var all = FinancialFormulas.withdrawal(5_000, 5_000, FinancialFormulas.WITHDRAWAL_RATE_INDIVIDUAL, 98, R);
        assertThat(all.refused()).isFalse();
        assertThat(all.sdAfter()).isZero();
        var more = FinancialFormulas.withdrawal(5_000, 5_001, FinancialFormulas.WITHDRAWAL_RATE_INDIVIDUAL, 98, R);
        assertThat(more.refused()).isTrue();
        assertThat(more.refusalReason()).isEqualTo("INSUFFICIENT_BALANCE");
        assertThat(more.sdAfter()).isEqualTo(5_000);
    }

    @Test
    void withdrawalLeavingNothingToReceiveIsRefused() {
        var w = FinancialFormulas.withdrawal(10_000, 100, FinancialFormulas.WITHDRAWAL_RATE_INDIVIDUAL, 98, R);
        assertThat(w.refusalReason()).isEqualTo("AMOUNT_TOO_LOW");
        assertThat(FinancialFormulas.MIN_WITHDRAWAL).isEqualTo(3_000);
    }

    @Test
    void onePercentRoundingIsCentralised() {
        assertThat(FinancialFormulas.percentOf(12_345, BigDecimal.ONE, RoundingMode.HALF_UP)).isEqualTo(123);
        assertThat(FinancialFormulas.percentOf(12_350, BigDecimal.ONE, RoundingMode.HALF_UP)).isEqualTo(124);
        assertThat(FinancialFormulas.percentOf(12_350, BigDecimal.ONE, RoundingMode.DOWN)).isEqualTo(123);
        assertThat(FinancialFormulas.percentOf(12_301, BigDecimal.ONE, RoundingMode.UP)).isEqualTo(124);
    }

    // ---------------------------------------------------------------- transfert

    @Test
    void transferAtFivePercent() {
        var t = FinancialFormulas.transfer(50_000, 50_000, 0, 0, 10_000, new BigDecimal("5"), R);
        assertThat(t.fee()).isEqualTo(500);
        assertThat(t.totalDebited()).isEqualTo(10_500);
        assertThat(t.senderSdAfter()).isEqualTo(39_500);
        assertThat(t.senderSpAfter()).isEqualTo(39_500);
        assertThat(t.recipientSdAfter()).isEqualTo(10_000);
        assertThat(t.recipientSpAfter()).isEqualTo(10_000);
        assertThat(t.cp()).isEqualTo(150);            // 1,5 % de MT
        assertThat(t.unallocatedFee()).isEqualTo(350);
    }

    @Test
    void transferAtFourAndThreeAndHalfPercent() {
        var four = FinancialFormulas.transfer(50_000, 50_000, 5_000, 4_900, 10_000, new BigDecimal("4"), R);
        assertThat(four.fee()).isEqualTo(400);
        assertThat(four.totalDebited()).isEqualTo(10_400);
        assertThat(four.recipientSdAfter()).isEqualTo(15_000);
        assertThat(four.recipientSpAfter()).isEqualTo(14_900);
        assertThat(four.cp()).isEqualTo(150);
        var threeHalf = FinancialFormulas.transfer(50_000, 50_000, 0, 0, 10_000, new BigDecimal("3.5"), R);
        assertThat(threeHalf.fee()).isEqualTo(350);
        assertThat(threeHalf.totalDebited()).isEqualTo(10_350);
        assertThat(threeHalf.cp()).isEqualTo(150);
        assertThat(threeHalf.unallocatedFee()).isEqualTo(200);
    }

    @Test
    void transferRefusedWhenSpfMinusTotalIsZeroOrLess() {
        assertThat(FinancialFormulas.transfer(10_500, 10_500, 0, 0, 10_000, new BigDecimal("5"), R).refusalReason())
                .isEqualTo("SPF_CONDITION"); // = 0 : refusé (≤ 0)
        assertThat(FinancialFormulas.transfer(20_000, 10_000, 0, 0, 10_000, new BigDecimal("5"), R).refusalReason())
                .isEqualTo("SPF_CONDITION");
        assertThat(FinancialFormulas.transfer(10_501, 10_501, 0, 0, 10_000, new BigDecimal("5"), R).refused()).isFalse();
    }

    @Test
    void onlyTheThreeAuthorisedRatesAreAccepted() {
        assertThatThrownBy(() -> FinancialFormulas.transfer(50_000, 50_000, 0, 0, 1_000, new BigDecimal("2"), R))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(FinancialFormulas.isAllowedTransferRate(new BigDecimal("3.50"))).isTrue();
    }

    // ---------------------------------------------------------------- montants maximaux annoncés à l'utilisateur

    @Test
    void maxTransferIsTheLargestAcceptedAmount() {
        BigDecimal p = new BigDecimal("5");
        long[][] cases = { {50_000, 50_000}, {50_000, 30_000}, {1_000, 1_000}, {10, 10} };
        for (long[] c : cases) {
            long sd = c[0], sp = c[1];
            long brute = 0;
            for (long mt = 1; mt <= sd; mt++) {
                if (!FinancialFormulas.transfer(sd, sp, 0, 0, mt, p, R).refused()) {
                    brute = mt;
                }
            }
            assertThat(FinancialFormulas.maxTransfer(sd, sp, p, R)).as("SD=%d SP=%d", sd, sp).isEqualTo(brute);
        }
    }
}
