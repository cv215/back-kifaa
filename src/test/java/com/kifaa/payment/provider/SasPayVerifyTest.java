package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.payment.provider.PaymentProviderAdapter.Kind;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** Vérification active (GET …/verify/) et page de paiement de l'opérateur (checkout_url). Exemples : docs.saspay.me. */
class SasPayVerifyTest {

    private static final String PAYIN_ID = "9c3f2a10-4b7e-4f1a-9d2e-9b6a7c1e4a02";
    private static final String PAYOUT_ID = "a4b5c6d7-e8f9-4a0b-8c1d-2e3f4a5b6c7d";

    private static SasPayPaymentProvider provider() {
        AppEnvironment env = mock(AppEnvironment.class);
        when(env.isSandbox()).thenReturn(true);
        when(env.financial()).thenReturn(AppEnvironment.SANDBOX);
        KifaaProperties props = new KifaaProperties(null, null, null, null,
                new KifaaProperties.Payments(true, "x".repeat(32), new KifaaProperties.SasPay(true,
                        "https://sandbox-api.saspay.me/api/v1", "sk_test_abc", "whsec_x", "CM", "XAF", 20)), null);
        return new SasPayPaymentProvider(props, env, new ObjectMapper(),
                Clock.fixed(Instant.parse("2026-12-10T10:00:00Z"), ZoneOffset.UTC));
    }

    /** Réponse de GET /payments/{id}/verify/ (DEDUCTED : le payeur paie le montant, KIFAA reçoit montant - frais). */
    private static String payin(String status) {
        return "{\"success\":true,\"code\":200,\"data\":{\"id\":\"" + PAYIN_ID + "\",\"reference\":\"TXN-20260812-000512\","
                + "\"transaction_type\":\"PAIEMENT\",\"flow_direction\":\"INBOUND\",\"requested_amount\":\"2500.00\","
                + "\"fee_charge_mode\":\"DEDUCTED\",\"client_fee\":\"87.50\",\"debited_amount\":\"2500.00\","
                + "\"net_amount\":\"2412.50\",\"currency\":\"XAF\",\"status\":\"" + status + "\"}}";
    }

    /** Événement de test du tableau de bord SasPay, signé, sans transaction : accepté, sans effet. */
    @Test
    void signedTestEventWithoutTransactionIsAccepted() {
        String body = "{\"event\":\"webhook.test\",\"data\":{}}";
        String ts = String.valueOf(Instant.parse("2026-12-10T10:00:00Z").getEpochSecond());
        String sig = com.kifaa.shared.crypto.Hashing.hmacSha256Hex("whsec_x", ts + "." + body);
        ProviderEvent ev = provider().verifyAndParse(java.util.Map.of(SasPayPaymentProvider.SIGNATURE_HEADER, sig,
                SasPayPaymentProvider.TIMESTAMP_HEADER, ts), body);
        assertThat(ev.outcome()).isEqualTo(Outcome.PENDING);
        assertThat(ev.eventId()).startsWith("test-").endsWith(":webhook.test");
    }

    @Test
    void successBecomesTheSameEventAsTheWebhook() {
        ProviderEvent ev = provider().fromVerify(Kind.COLLECTION, PAYIN_ID, payin("SUCCESS")).orElseThrow();
        // même identifiant qu'une notification transaction.success : jamais appliqué deux fois
        assertThat(ev.eventId()).isEqualTo(PAYIN_ID + ":transaction.success");
        assertThat(ev.outcome()).isEqualTo(Outcome.SUCCEEDED);
        assertThat(ev.amount()).isEqualTo(2500);
        assertThat(ev.charged()).isEqualTo(2500);
        assertThat(ev.feeMode()).isEqualTo("DEDUCTED");
        // commission 87,50 / net 2 412,50 : commission au FCFA supérieur, net au FCFA inférieur, somme = montant
        assertThat(ev.fee()).isEqualTo(88);
        assertThat(ev.netAmount()).isEqualTo(2412);
        assertThat(ev.fee() + ev.netAmount()).isEqualTo(ev.amount());
    }

    @Test
    void failedAndCancelledAreFinalFailures() {
        assertThat(provider().fromVerify(Kind.COLLECTION, PAYIN_ID, payin("FAILED")).orElseThrow().outcome())
                .isEqualTo(Outcome.FAILED);
        ProviderEvent c = provider().fromVerify(Kind.COLLECTION, PAYIN_ID, payin("CANCELLED")).orElseThrow();
        assertThat(c.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(c.eventId()).isEqualTo(PAYIN_ID + ":transaction.cancelled");
    }

    @Test
    void pendingOrForeignOrUnreadableResponsesConcludeNothing() {
        assertThat(provider().fromVerify(Kind.COLLECTION, PAYIN_ID, payin("PENDING"))).isEmpty();
        assertThat(provider().fromVerify(Kind.COLLECTION, "autre-operation-123", payin("SUCCESS"))).isEmpty();
        assertThat(provider().fromVerify(Kind.COLLECTION, PAYIN_ID, "<html>erreur</html>")).isEmpty();
    }

    @Test
    void payoutVerifyWithoutEnvelope() {
        String raw = "{\"message\":\"Payout transaction fetched successfully\",\"id\":\"" + PAYOUT_ID + "\","
                + "\"transaction_type\":\"RETRAIT\",\"requested_amount\":\"10000.00\",\"fee_charge_mode\":\"DEDUCTED\","
                + "\"client_fee\":\"150.00\",\"debited_amount\":\"10000.00\",\"net_amount\":\"9850.00\","
                + "\"currency\":\"XAF\",\"status\":\"SUCCESS\"}";
        ProviderEvent ev = provider().fromVerify(Kind.PAYOUT, PAYOUT_ID, raw).orElseThrow();
        assertThat(ev.outcome()).isEqualTo(Outcome.SUCCEEDED);
        assertThat(ev.amount()).isEqualTo(10000);
        assertThat(ev.fee()).isEqualTo(150);
        assertThat(ev.netAmount()).isEqualTo(9850);
    }

    @Test
    void fractionalFeesAreRoundedPrudently() {
        assertThat(SasPayPaymentProvider.feeAmount("35.35")).isEqualTo(36);
        assertThat(SasPayPaymentProvider.netAmount("974.65")).isEqualTo(974);
        assertThat(SasPayPaymentProvider.feeAmount("35.00")).isEqualTo(35);
        assertThat(SasPayPaymentProvider.netAmount("-1.00")).isEqualTo(-1);
        assertThat(SasPayPaymentProvider.feeAmount("abc")).isEqualTo(-1);
        // montant débité : toujours entier, contrôle strict
        assertThat(SasPayPaymentProvider.optionalAmount("1010.50")).isEqualTo(-1);
    }

    @Test
    void checkoutUrlMustBeHttps() {
        assertThat(SasPayPaymentProvider.safeCheckoutUrl("https://pay.example-operator.cm/checkout/abc"))
                .isEqualTo("https://pay.example-operator.cm/checkout/abc");
        assertThat(SasPayPaymentProvider.safeCheckoutUrl("")).isNull();
        assertThat(SasPayPaymentProvider.safeCheckoutUrl(null)).isNull();
        assertThat(SasPayPaymentProvider.safeCheckoutUrl("http://pay.example.cm/x")).isNull();
        assertThat(SasPayPaymentProvider.safeCheckoutUrl("javascript:alert(1)")).isNull();
    }
    @Test
    void listOfReceivedTransactionsKeepsOnlySuccessfulInboundAndReturnsCursor() {
        String page = "{\"success\":true,\"code\":200,\"data\":{\"next\":\"https://api.saspay.me/api/v1/transactions/?cursor=cD0yMDI2&page_size=200\","
                + "\"previous\":null,\"results\":["
                + "{\"id\":\"" + PAYIN_ID + "\",\"reference\":\"TXN-1\",\"flow_direction\":\"INBOUND\",\"transaction_type\":\"PAIEMENT\","
                + "\"requested_amount\":\"1000.00\",\"fee_charge_mode\":\"DEDUCTED\",\"client_fee\":\"35.00\",\"debited_amount\":\"1000.00\","
                + "\"net_amount\":\"965.00\",\"status\":\"SUCCESS\",\"operation_msisdn\":\"237670000000\",\"created_at\":\"2026-12-26T07:45:00Z\"},"
                + "{\"id\":\"" + PAYOUT_ID + "\",\"flow_direction\":\"OUTBOUND\",\"requested_amount\":\"500.00\",\"status\":\"SUCCESS\"}]}}";
        java.util.List<SasPayPaymentProvider.ReceivedTransaction> out = new java.util.ArrayList<>();
        String cursor = provider().parseReceivedPage(page, out);

        assertThat(cursor).isEqualTo("cD0yMDI2");
        assertThat(out).hasSize(1);
        var t = out.get(0);
        assertThat(t.amount()).isEqualTo(1000);
        assertThat(t.createdAt()).isEqualTo(Instant.parse("2026-12-26T07:45:00Z"));
        assertThat(t.event().outcome()).isEqualTo(Outcome.SUCCEEDED);
        assertThat(t.event().eventId()).isEqualTo(PAYIN_ID + ":transaction.success");
        assertThat(t.event().netAmount()).isEqualTo(965L);
    }
}
