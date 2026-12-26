package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

/** Grille GET /pricing/my-rates/ au format réellement renvoyé par SasPay (liste sous « data »). */
class SasPayRatesTest {

    private static final String REAL_SHAPE = """
            {"success": true, "data": [
              {"country_code": "CM", "network_code": "mtn_cm",
               "payout": {"available": true, "tiers": [
                 {"min_fee": 102.0, "min_amount": 0.0, "max_amount": 100000000.0, "percent": 2.7, "fixed": 100.0,
                  "floor_amount": null, "cap_amount": null, "fee_charge_mode": "ADD_ON"}]}},
              {"country_code": "CM", "network_code": "orange_cm",
               "payout": {"available": false, "tiers": []}}
            ]}""";

    private static JsonNode rates() throws Exception {
        return new ObjectMapper().readTree(REAL_SHAPE);
    }

    @Test
    void readsTheListWrappedInData() throws Exception {
        // 5 000 × 2,7 % + 100 = 235 FCFA
        assertThat(SasPayPaymentProvider.payoutFeeFromRates(rates(), "mtn_cm", 5000)).hasValue(235);
    }

    @Test
    void appliesTheMinimumFee() throws Exception {
        // 1 × 2,7 % + 100 = 100,027 → minimum SasPay 102 FCFA
        assertThat(SasPayPaymentProvider.payoutFeeFromRates(rates(), "mtn_cm", 1)).hasValue(102);
    }

    @Test
    void unavailableNetworkGivesNoFee() throws Exception {
        assertThat(SasPayPaymentProvider.payoutFeeFromRates(rates(), "orange_cm", 5000)).isEmpty();
        assertThat(SasPayPaymentProvider.payoutFeeFromRates(rates(), "moov_bf", 5000)).isEmpty();
    }
}
