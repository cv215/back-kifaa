package com.kifaa.commission.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.commission.domain.CommissionCalculator.CommissionException;
import com.kifaa.commission.domain.CommissionCalculator.RuleSnapshot;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;

class CommissionCalculatorTest {

    private static final RuleSnapshot CLIENT_PURCHASE_5 =
            new RuleSnapshot(true, new BigDecimal("5"), new BigDecimal("50"), new BigDecimal("50"), null);

    @Test
    void reproducesTheExampleOfTheSpecification() {
        var r = CommissionCalculator.calculate(100_000, CLIENT_PURCHASE_5);
        assertThat(r.payerTotal()).isEqualTo(102_500);
        assertThat(r.payeeNet()).isEqualTo(97_500);
        assertThat(r.total()).isEqualTo(5_000);
        assertThat(r.payerTotal()).isEqualTo(r.payeeNet() + r.total());
    }

    @Test
    void refusesPendingRule() {
        var pending = new RuleSnapshot(false, new BigDecimal("4"), null, null, null);
        assertThatThrownBy(() -> CommissionCalculator.calculate(1000, pending))
                .isInstanceOf(CommissionException.class).extracting("code").isEqualTo("COMMISSION_RULE_NOT_VALIDATED");
    }

    @Test
    void refusesUndefinedSplit() {
        var noSplit = new RuleSnapshot(true, new BigDecimal("3"), null, null, null);
        assertThatThrownBy(() -> CommissionCalculator.calculate(1000, noSplit))
                .extracting("code").isEqualTo("COMMISSION_SPLIT_NOT_DEFINED");
    }

    @Test
    void refusesNonIntegerResultWithoutValidatedRounding() {
        assertThatThrownBy(() -> CommissionCalculator.calculate(10_001, CLIENT_PURCHASE_5))
                .extracting("code").isEqualTo("ROUNDING_RULE_NOT_DEFINED");
    }

    @Test
    void conservesAmountsWhenRoundingIsDefined() {
        var rounded = new RuleSnapshot(true, new BigDecimal("5"), new BigDecimal("50"), new BigDecimal("50"), RoundingMode.HALF_UP);
        for (long amount = 1; amount < 5_000; amount += 37) {
            var r = CommissionCalculator.calculate(amount, rounded);
            assertThat(r.payerPart() + r.payeePart()).isEqualTo(r.total());
            assertThat(r.payerTotal()).isEqualTo(r.payeeNet() + r.total());
        }
    }

    @Test
    void refusesZeroOrNegativeAmount() {
        assertThatThrownBy(() -> CommissionCalculator.calculate(0, CLIENT_PURCHASE_5)).extracting("code").isEqualTo("INVALID_AMOUNT");
    }
}
