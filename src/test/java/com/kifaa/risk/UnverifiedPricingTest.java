package com.kifaa.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kifaa.commission.domain.CommissionCalculator;
import com.kifaa.commission.domain.CommissionCalculator.CommissionResult;
import com.kifaa.commission.domain.CommissionCalculator.RuleSnapshot;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.config.KifaaProperties;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.junit.jupiter.api.Test;

/** Tant que les documents ne sont pas validés : 5 % pour sa part d'un achat (dépôt gratuit, transfert testé à part). */
class UnverifiedPricingTest {

    private static final BigDecimal FIVE = BigDecimal.valueOf(5);
    private final KycStatusPort kyc = mock(KycStatusPort.class);
    private final KifaaProperties props = mock(KifaaProperties.class);
    private final UnverifiedPricing pricing = new UnverifiedPricing(kyc, props);

    @Test
    void unverifiedUserGetsFivePercentUntilDocumentsAreValidated() {
        when(props.risk()).thenReturn(new KifaaProperties.Risk(true, FIVE));
        when(kyc.isVerified(1L)).thenReturn(false);
        assertThat(pricing.rateFor(1L)).contains(FIVE);
        when(kyc.isVerified(1L)).thenReturn(true);
        assertThat(pricing.rateFor(1L)).isEmpty();
    }

    @Test
    void disabledWhenNoRateConfigured() {
        when(props.risk()).thenReturn(new KifaaProperties.Risk(true, null));
        assertThat(pricing.rateFor(1L)).isEmpty();
    }

    private static CommissionResult purchase(BigDecimal client, BigDecimal supplier) {
        // Règle active : 5 % partagés 50/50.
        CommissionResult normal = CommissionCalculator.calculate(100_000,
                new RuleSnapshot(true, FIVE, BigDecimal.valueOf(50), BigDecimal.valueOf(50), RoundingMode.DOWN));
        return CommissionCalculator.withMinimumRates(normal, client, supplier, RoundingMode.DOWN);
    }

    @Test
    void purchaseAmountsDependOnWhoIsVerified() {
        CommissionResult both = purchase(null, null);
        assertThat(both.payerTotal()).isEqualTo(102_500);
        assertThat(both.payeeNet()).isEqualTo(97_500);

        CommissionResult clientUnverified = purchase(FIVE, null);
        assertThat(clientUnverified.payerTotal()).isEqualTo(105_000);
        assertThat(clientUnverified.payeeNet()).isEqualTo(97_500);
        assertThat(clientUnverified.total()).isEqualTo(7_500);

        CommissionResult supplierUnverified = purchase(null, FIVE);
        assertThat(supplierUnverified.payerTotal()).isEqualTo(102_500);
        assertThat(supplierUnverified.payeeNet()).isEqualTo(95_000);

        CommissionResult none = purchase(FIVE, FIVE);
        assertThat(none.payerTotal()).isEqualTo(105_000);
        assertThat(none.payeeNet()).isEqualTo(95_000);
        assertThat(none.total()).isEqualTo(10_000);
    }
}
