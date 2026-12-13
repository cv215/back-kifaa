package com.kifaa.finance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kifaa.finance.domain.FinancialRuleVersion;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.risk.UnverifiedPricing;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Transfert : 5 % pour tout expéditeur non vérifié, puis 5 / 4 / 3,5 % selon le profil une fois les documents validés. */
class UnverifiedTransferRateTest {

    private final UnverifiedPricing pricing = mock(UnverifiedPricing.class);
    private final FinancialEngine engine = new FinancialEngine(null, null, null, null, pricing);
    private final FinancialRuleVersion v = mock(FinancialRuleVersion.class);

    private User sender(User.AccountType type, boolean supplierMode) {
        User u = mock(User.class);
        when(u.getId()).thenReturn(1L);
        when(u.getAccountType()).thenReturn(type);
        when(u.getActiveMode()).thenReturn(supplierMode ? User.Mode.SUPPLIER : User.Mode.CLIENT);
        return u;
    }

    @Test
    void ratesBeforeAndAfterValidation() {
        when(v.getTransferRateClient()).thenReturn(new BigDecimal("5"));
        when(v.getTransferRateSupplier()).thenReturn(new BigDecimal("4"));
        when(v.getBusinessTransferMode()).thenReturn("RATE");
        when(v.getTransferRateBusiness()).thenReturn(new BigDecimal("3.5"));

        when(pricing.rateFor(1L)).thenReturn(Optional.of(new BigDecimal("5")));
        assertThat(engine.transferRate(v, sender(User.AccountType.INDIVIDUAL, true))).isEqualByComparingTo("5");
        assertThat(engine.transferRate(v, sender(User.AccountType.BUSINESS, false))).isEqualByComparingTo("5");

        when(pricing.rateFor(1L)).thenReturn(Optional.empty());
        assertThat(engine.transferRate(v, sender(User.AccountType.INDIVIDUAL, true))).isEqualByComparingTo("4");
        assertThat(engine.transferRate(v, sender(User.AccountType.INDIVIDUAL, false))).isEqualByComparingTo("5");
        assertThat(engine.transferRate(v, sender(User.AccountType.BUSINESS, false))).isEqualByComparingTo("3.5");
    }
}
