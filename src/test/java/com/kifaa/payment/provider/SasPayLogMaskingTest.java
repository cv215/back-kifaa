package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SasPayLogMaskingTest {

    @Test
    void numbersAreMaskedAndBodyTruncated() {
        assertThat(SasPayPaymentProvider.forLog("{\"phone\":\"237690000000\",\"code\":\"E12\"}"))
                .isEqualTo("{\"phone\":\"######\",\"code\":\"E12\"}");
        assertThat(SasPayPaymentProvider.forLog("x".repeat(500))).hasSize(303).endsWith("...");
        assertThat(SasPayPaymentProvider.forLog(null)).isEmpty();
    }
}
