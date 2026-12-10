package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.payment.provider.PaymentProviderAdapter.InvalidSignatureException;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SasPayPaymentProviderTest {

    private static final String SECRET = "whsec_test_0123456789abcdef";
    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    private static KifaaProperties.SasPay cfg(String url, String key) {
        return new KifaaProperties.SasPay(true, url, key, SECRET, "CM", "XAF", 20);
    }

    private static AppEnvironment env(boolean sandbox) {
        AppEnvironment e = mock(AppEnvironment.class);
        when(e.isSandbox()).thenReturn(sandbox);
        when(e.financial()).thenReturn(sandbox ? AppEnvironment.SANDBOX : AppEnvironment.LIVE);
        return e;
    }

    private static SasPayPaymentProvider provider() {
        KifaaProperties props = new KifaaProperties(null, null, null, null,
                new KifaaProperties.Payments(true, "x".repeat(32),
                        cfg("https://sandbox-api.saspay.me/api/v1", "sk_test_abc")), null);
        return new SasPayPaymentProvider(props, env(true), new ObjectMapper(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Map<String, String> signed(long ts, String body) {
        return Map.of("x-webhook-timestamp", String.valueOf(ts),
                "x-webhook-signature", Hashing.hmacSha256Hex(SECRET, ts + "." + body));
    }

    private static final String SUCCESS = "{\"event\":\"transaction.success\",\"data\":{\"id\":\"a8a8c2cf\",\"status\":\"SUCCESS\","
            + "\"amount\":\"1000.00\",\"fee\":\"25.00\",\"charged\":\"1025.00\",\"currency\":\"XAF\"}}";

    @Test
    void sandboxEnvironmentRequiresSandboxHostAndTestKey() {
        AppEnvironment sbx = env(true);
        SasPayPaymentProvider.validate(cfg("https://sandbox-api.saspay.me/api/v1", "sk_test_x"), sbx);
        // Une clé de test envoyée à l'hôte de production déplace de l'argent réel chez SasPay : refusé.
        assertThatThrownBy(() -> SasPayPaymentProvider.validate(cfg("https://api.saspay.me/api/v1", "sk_test_x"), sbx))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SasPayPaymentProvider.validate(cfg("https://sandbox-api.saspay.me/api/v1", "sk_live_x"), sbx))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void liveEnvironmentRequiresLiveHostAndLiveKey() {
        AppEnvironment live = env(false);
        SasPayPaymentProvider.validate(cfg("https://api.saspay.me/api/v1", "sk_live_x"), live);
        assertThatThrownBy(() -> SasPayPaymentProvider.validate(cfg("https://sandbox-api.saspay.me/api/v1", "sk_live_x"), live))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> SasPayPaymentProvider.validate(cfg("http://api.saspay.me/api/v1", "sk_live_x"), live))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void validSignatureIsAcceptedAndParsed() {
        var ev = provider().verifyAndParse(signed(NOW.getEpochSecond(), SUCCESS), SUCCESS);
        assertThat(ev.outcome()).isEqualTo(Outcome.SUCCEEDED);
        assertThat(ev.providerReference()).isEqualTo("a8a8c2cf");
        assertThat(ev.amount()).isEqualTo(1000);
        assertThat(ev.eventId()).isEqualTo("a8a8c2cf:transaction.success");
    }

    @Test
    void tamperedBodyOrWrongSecretIsRejected() {
        var headers = signed(NOW.getEpochSecond(), SUCCESS);
        String tampered = SUCCESS.replace("1000.00", "9000.00");
        assertThatThrownBy(() -> provider().verifyAndParse(headers, tampered)).isInstanceOf(InvalidSignatureException.class);
        assertThatThrownBy(() -> provider().verifyAndParse(Map.of("x-webhook-timestamp", String.valueOf(NOW.getEpochSecond()),
                "x-webhook-signature", Hashing.hmacSha256Hex("other", NOW.getEpochSecond() + "." + SUCCESS)), SUCCESS))
                .isInstanceOf(InvalidSignatureException.class);
        assertThatThrownBy(() -> provider().verifyAndParse(Map.of(), SUCCESS)).isInstanceOf(InvalidSignatureException.class);
    }

    @Test
    void staleTimestampIsRejected() {
        long old = NOW.getEpochSecond() - 301;
        assertThatThrownBy(() -> provider().verifyAndParse(signed(old, SUCCESS), SUCCESS))
                .isInstanceOf(InvalidSignatureException.class);
        assertThat(provider().verifyAndParse(signed(NOW.getEpochSecond() - 299, SUCCESS), SUCCESS).outcome())
                .isEqualTo(Outcome.SUCCEEDED);
    }

    @Test
    void eventMapping() {
        SasPayPaymentProvider p = provider();
        assertThat(p.parse("{\"event\":\"transaction.failed\",\"data\":{\"id\":\"x\",\"status\":\"FAILED\",\"amount\":\"500.00\"}}").outcome())
                .isEqualTo(Outcome.FAILED);
        assertThat(p.parse("{\"event\":\"transaction.created\",\"data\":{\"id\":\"x\",\"status\":\"PENDING\"}}").outcome())
                .isEqualTo(Outcome.PENDING);
        // Événement et statut incohérents : rapprochement manuel, jamais de crédit.
        assertThat(p.parse("{\"event\":\"transaction.success\",\"data\":{\"id\":\"x\",\"status\":\"PENDING\",\"amount\":\"500.00\"}}").outcome())
                .isEqualTo(Outcome.UNKNOWN);
    }

    @Test
    void amounts() {
        assertThat(SasPayPaymentProvider.decimal(2500)).isEqualTo("2500.00");
        assertThat(SasPayPaymentProvider.wholeAmount("2500.00")).isEqualTo(2500);
        assertThat(SasPayPaymentProvider.wholeAmount("2500.50")).isEqualTo(-1);
        assertThat(SasPayPaymentProvider.wholeAmount(null)).isEqualTo(-1);
    }

    @Test
    void networkCodes() {
        assertThat(provider().network("MTN_MOMO")).isEqualTo("mtn_cm");
        assertThat(provider().network("ORANGE_MONEY")).isEqualTo("orange_cm");
    }
}
