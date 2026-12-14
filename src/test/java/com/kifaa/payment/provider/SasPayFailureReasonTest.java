package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Motif d'échec lu dans GET /transactions/{id}/ (exemple de docs.saspay.me : attempts[].error_message). */
class SasPayFailureReasonTest {

    private static SasPayPaymentProvider provider() {
        AppEnvironment env = mock(AppEnvironment.class);
        when(env.isSandbox()).thenReturn(true);
        when(env.financial()).thenReturn(AppEnvironment.SANDBOX);
        KifaaProperties props = new KifaaProperties(null, null, null, null,
                new KifaaProperties.Payments(true, "x".repeat(32), new KifaaProperties.SasPay(true,
                        "https://sandbox-api.saspay.me/api/v1", "sk_test_abc", "whsec_x", "CM", "XAF", 20)), null);
        return new SasPayPaymentProvider(props, env, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-14T10:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void latestAttemptErrorIsTheReason() {
        String raw = "{\"data\":{\"id\":\"x\",\"status\":\"FAILED\",\"attempts\":[{\"status\":\"FAILED\",\"error_code\":\"\","
                + "\"error_message\":\"Premier essai\"},{\"status\":\"FAILED\",\"error_code\":\"\","
                + "\"error_message\":\"Solde opérateur insuffisant côté gateway\"}],"
                + "\"status_logs\":[{\"reason\":\"Échec côté gateway\"}]}}";
        assertThat(provider().reasonFrom(raw)).contains("Solde opérateur insuffisant côté gateway");
    }

    @Test
    void statusLogReasonWhenNoAttemptMessage() {
        String raw = "{\"data\":{\"attempts\":[{\"error_message\":\"\"}],\"status_logs\":[{\"reason\":\"Refusé par le payeur\"}]}}";
        assertThat(provider().reasonFrom(raw)).contains("Refusé par le payeur");
    }

    @Test
    void noReasonOrUnreadable() {
        assertThat(provider().reasonFrom("{\"data\":{\"status\":\"FAILED\"}}")).isEmpty();
        assertThat(provider().reasonFrom("not json")).isEmpty();
    }

    @Test
    void immediateRefusalMessageIsShownWithNumbersMasked() {
        SasPayPaymentProvider p = provider();
        assertThat(p.errorMessage("{\"message\":\"Réseau inconnu ou inactif : 'mtn_xx'.\",\"code\":\"invalid_method\"}"))
                .isEqualTo("Réseau inconnu ou inactif : 'mtn_xx'.");
        assertThat(p.errorMessage("{\"message\":\"Numéro 237690000000 invalide\"}")).doesNotContain("237690000000");
        assertThat(p.errorMessage("<html>")).isNull();
    }
}
