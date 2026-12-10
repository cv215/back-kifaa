package com.kifaa.finance.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.finance.domain.FinancialFormulas.WithdrawalScenario;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;

/** Formules de l'instruction technique, vérifiées à la main sur des cas chiffrés. */
class FinancialFormulasTest {

    private static final RoundingMode R = RoundingMode.HALF_UP;

    // ---------------------------------------------------------------- dépôt

    @Test
    void depositCreditsSdWithAmountAndSpWithNetAfterSaspay() {
        var d = FinancialFormulas.deposit(0, 0, 100_000, 98_250);
        assertThat(d.sdAfter()).isEqualTo(100_000);
        assertThat(d.spAfter()).isEqualTo(98_250);
        assertThat(d.saspayFee()).isEqualTo(1_750);
        assertThat(d.cp()).isZero();
        var again = FinancialFormulas.deposit(100_000, 98_250, 10_000, 10_000);
        assertThat(again.sdAfter()).isEqualTo(110_000);
        assertThat(again.spAfter()).isEqualTo(108_250);
        assertThatThrownBy(() -> FinancialFormulas.deposit(0, 0, 1_000, 1_001)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---------------------------------------------------------------- retrait

    @Test
    void withdrawalScenarioA_spMinusMrNegative_isRefusedWithoutChange() {
        var w = FinancialFormulas.withdrawal(100_000, 98_250, 98_251, R);
        assertThat(w.scenario()).isEqualTo(WithdrawalScenario.A_REFUSED);
        assertThat(w.refused()).isTrue();
        assertThat(w.sdAfter()).isEqualTo(100_000);
        assertThat(w.spAfter()).isEqualTo(98_250);
        assertThat(w.cp()).isZero();
    }

    @Test
    void withdrawalScenarioB_appliesOnePercentOfInitialSd_andNoCommissionWhileSpBelowSd() {
        // SD = 100 000 ; SP = 98 250 ; MR = 49 250
        var w = FinancialFormulas.withdrawal(100_000, 98_250, 49_250, R);
        assertThat(w.scenario()).isEqualTo(WithdrawalScenario.B_PARTIAL);
        assertThat(w.onePercentOfSd()).isEqualTo(1_000);              // 1/100 × SD initial
        assertThat(w.sdAfter()).isEqualTo(100_000 - (49_250 + 1_000)); // 49 750
        assertThat(w.spFormula()).isEqualTo(98_250 - 49_250);          // 49 000
        assertThat(w.cp()).isZero();                                   // SP - SD = -750 ≤ 0
        assertThat(w.spAfter()).isEqualTo(49_000);
        assertThat(w.sdDebit()).isEqualTo(50_250);
    }

    @Test
    void withdrawalScenarioB_generatesCommissionWhenSpExceedsSd() {
        // SD = 200 000 ; SP = 200 000 (aucun frais SASPAY non recouvré) ; MR = 50 000
        var w = FinancialFormulas.withdrawal(200_000, 200_000, 50_000, R);
        assertThat(w.onePercentOfSd()).isEqualTo(2_000);
        assertThat(w.sdAfter()).isEqualTo(148_000);
        assertThat(w.spFormula()).isEqualTo(150_000);
        assertThat(w.cp()).isEqualTo(2_000);         // SP - SD = 150 000 - 148 000
        assertThat(w.spAfter()).isEqualTo(148_000);  // la commission prélevée sort du solde réel du client
    }

    @Test
    void withdrawalScenarioC_spEqualsMr_emptiesAccountWithoutCommission() {
        var w = FinancialFormulas.withdrawal(100_000, 98_250, 98_250, R);
        assertThat(w.scenario()).isEqualTo(WithdrawalScenario.C_TOTAL);
        assertThat(w.sdAfter()).isZero();
        assertThat(w.spAfter()).isZero();
        assertThat(w.cp()).isZero();
        assertThat(w.sdDebit()).isEqualTo(100_000);
    }

    @Test
    void withdrawalNeverLeavesANegativeSd() {
        // SD = SP = 1 000 ; MR = 999 : SP - MR > 0 mais SD - (999 + 10) < 0
        var w = FinancialFormulas.withdrawal(1_000, 1_000, 999, R);
        assertThat(w.refused()).isTrue();
        assertThat(w.refusalReason()).isEqualTo("SD_WOULD_BE_NEGATIVE");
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
}
