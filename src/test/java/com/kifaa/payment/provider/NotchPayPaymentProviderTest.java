package com.kifaa.payment.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.payment.provider.PaymentProviderAdapter.CollectionRequest;
import com.kifaa.payment.provider.PaymentProviderAdapter.InitResult;
import com.kifaa.payment.provider.PaymentProviderAdapter.InvalidSignatureException;
import com.kifaa.payment.provider.PaymentProviderAdapter.Kind;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.PaymentProviderAdapter.Payer;
import com.kifaa.payment.provider.PaymentProviderAdapter.PayoutRequest;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderException;
import com.kifaa.payment.provider.PaymentProviderAdapter.RateLimitedException;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.sun.net.httpserver.HttpServer;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Adaptateur Notch Pay contre un serveur HTTP local (formats : developer.notchpay.co). Aucun appel réel. */
class NotchPayPaymentProviderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Payer PAYER = new Payer("670000000", "client@example.com", "Awa", "Test");
    private static final CollectionRequest DEPOSIT = new CollectionRequest("MTN_MOMO", "PAY-1", "7-key", 10_000, PAYER);
    private static final PayoutRequest WITHDRAWAL =
            new PayoutRequest("ORANGE_MONEY", "PO-1", "7-key", 10_000, "+237690000000", "Awa Test");

    private record Call(String method, String path, String authorization, String grant, JsonNode body) {
    }

    private record Answer(int status, String body) {
    }

    private final List<Call> calls = new ArrayList<>();
    private final Deque<Answer> answers = new ArrayDeque<>();
    private HttpServer server;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            byte[] in = ex.getRequestBody().readAllBytes();
            calls.add(new Call(ex.getRequestMethod(), ex.getRequestURI().getPath(),
                    ex.getRequestHeaders().getFirst("Authorization"), ex.getRequestHeaders().getFirst("X-Grant"),
                    in.length == 0 ? null : MAPPER.readTree(in)));
            Answer a = answers.isEmpty() ? new Answer(500, "{}") : answers.poll();
            byte[] out = a.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(a.status(), out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static KifaaProperties.NotchPay cfg(String pub, String priv, String hash) {
        return new KifaaProperties.NotchPay(true, pub, priv, hash, "CM", "XAF", new BigDecimal("2.5"), BigDecimal.ONE, 5);
    }

    private static AppEnvironment env(boolean sandbox) {
        AppEnvironment env = mock(AppEnvironment.class);
        when(env.isSandbox()).thenReturn(sandbox);
        when(env.financial()).thenReturn(sandbox ? "SANDBOX" : "LIVE");
        return env;
    }

    private NotchPayPaymentProvider provider() {
        return new NotchPayPaymentProvider(cfg("pk_test_a", "sk_test_b", "hsk_test_c"), env(true), MAPPER,
                "http://127.0.0.1:" + server.getAddress().getPort());
    }

    private void answer(int status, String body) {
        answers.add(new Answer(status, body));
    }

    private static String payment(String ref, String status, long amount) {
        return "{\"code\":201,\"transaction\":{\"id\":\"pay_1\",\"reference\":\"" + ref + "\",\"amount\":" + amount
                + ",\"currency\":\"XAF\",\"status\":\"" + status + "\"},\"authorization_url\":\"https://pay.notchpay.co/" + ref + "\"}";
    }

    private static String transfer(String ref, String status, long amount) {
        return "{\"code\":201,\"transfer\":{\"id\":\"trf_1\",\"reference\":\"" + ref + "\",\"amount\":" + amount
                + ",\"currency\":\"XAF\",\"status\":\"" + status + "\"}}";
    }

    // ---------- Démarrage ----------

    @Test
    void keysMustMatchTheEnvironment() {
        NotchPayPaymentProvider.validate(cfg("pk_test_a", "sk_test_b", "c"), env(true));
        NotchPayPaymentProvider.validate(cfg("pk_test.a", "sk_test.b", "hsk_test.c"), env(true)); // format réel du compte
        NotchPayPaymentProvider.validate(cfg("pk.a", "sk.b", "c"), env(false));
        assertThatThrownBy(() -> NotchPayPaymentProvider.validate(cfg("pk_test.a", "sk_test.b", "hsk_test.c"), env(false)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> NotchPayPaymentProvider.validate(cfg("pk.a", "sk.b", "c"), env(true)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> NotchPayPaymentProvider.validate(cfg("pk_test_a", "sk.b", "c"), env(false)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> NotchPayPaymentProvider.validate(cfg("pk.a", "sk.b", ""), env(false)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("HASH_KEY");
    }

    // ---------- Collecte ----------

    @Test
    void depositCreatesThePaymentThenPushesThePromptToThePhone() {
        answer(201, payment("trx.abc", "pending", 10_000));
        answer(202, "{\"code\":202,\"status\":\"Accepted\"}");
        InitResult r = provider().initiateCollection(DEPOSIT);

        assertThat(r.providerReference()).isEqualTo("trx.abc");
        assertThat(r.checkoutUrl()).isNull();
        assertThat(calls).hasSize(2);
        assertThat(calls.get(0).path()).isEqualTo("/payments");
        assertThat(calls.get(0).authorization()).isEqualTo("pk_test_a");
        assertThat(calls.get(0).grant()).isNull();
        assertThat(calls.get(0).body().get("amount").asLong()).isEqualTo(10_000);
        assertThat(calls.get(1).path()).isEqualTo("/payments/trx.abc");
        assertThat(calls.get(1).body().get("channel").asText()).isEqualTo("cm.mtn");
        assertThat(calls.get(1).body().at("/data/phone").asText()).isEqualTo("+237670000000");
    }

    @Test
    void refusedChargeGivesTheReasonWithoutTheNumber() {
        answer(201, payment("trx.abc", "pending", 10_000));
        answer(422, "{\"code\":422,\"message\":\"Validation\",\"errors\":{\"phone\":[\"Invalid number 237670000000\"]}}");
        assertThatThrownBy(() -> provider().initiateCollection(DEPOSIT))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.refused()).isTrue();
                    assertThat(e.reason()).isEqualTo("Invalid number ######");
                });
    }

    @Test
    void lostChargeAnswerKeepsThePaymentPending() {
        answer(201, payment("trx.abc", "pending", 10_000));
        answer(503, "{}");
        InitResult r = provider().initiateCollection(DEPOSIT);
        assertThat(r.providerReference()).isEqualTo("trx.abc");
        assertThat(r.checkoutUrl()).isEqualTo("https://pay.notchpay.co/trx.abc");
    }

    @Test
    void theCustomerIsToldWhichCodeToDialWhenNoPromptAppears() {
        answer(201, payment("trx.abc", "pending", 10_000));
        answer(202, "{\"code\":202,\"action\":\"confirm\",\"message\":\"Payment is being processed\"}");
        InitResult r = provider().initiateCollection(DEPOSIT);
        assertThat(r.ussdCode()).isEqualTo("*126#");
        assertThat(r.instructions()).contains("code secret").contains("*126#");
        assertThat(NotchPayPaymentProvider.ussdCode("ORANGE_MONEY", null)).isEqualTo("#150*50#");
        assertThat(NotchPayPaymentProvider.ussdCode("ORANGE_MONEY", "Confirm your transaction by dialing #150#"))
                .isEqualTo("#150#");
        assertThat(NotchPayPaymentProvider.ussdCode("CARD", null)).isNull();
    }

    @Test
    void configurationErrorIsNotShownToTheCustomer() {
        answer(403, "{\"message\":\"IP not allowed\"}");
        assertThatThrownBy(() -> provider().initiatePayout(WITHDRAWAL))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.reason()).isNull());
    }

    // ---------- Retrait ----------

    @Test
    void withdrawalSendsTheNetAmountSoThatTheFeeFitsInTheRequestedAmount() {
        NotchPayPaymentProvider p = provider();
        for (long mp : new long[]{500, 1_000, 2_000, 9_999, 10_000, 10_100, 123_457, 5_000_000}) {
            long sent = mp - p.payoutFee(mp);
            assertThat(sent + NotchPayPaymentProvider.percentUp(sent, BigDecimal.ONE)).isLessThanOrEqualTo(mp);
            assertThat(sent + 1 + NotchPayPaymentProvider.percentUp(sent + 1, BigDecimal.ONE)).isGreaterThan(mp);
        }
        answer(201, transfer("kifaa-x", "pending", 9_900));
        p.initiatePayout(WITHDRAWAL);
        Call c = calls.get(0);
        assertThat(c.path()).isEqualTo("/transfers");
        assertThat(c.grant()).isEqualTo("sk_test_b");
        assertThat(c.body().get("amount").asLong()).isEqualTo(9_900);
        assertThat(c.body().get("channel").asText()).isEqualTo("cm.orange");
        assertThat(c.body().at("/recipient/account_number").asText()).isEqualTo("+237690000000");
        assertThat(c.body().at("/recipient/name").asText()).isEqualTo("Awa Test");
        assertThat(p.estimatePayoutFee("ORANGE_MONEY", 10_000)).hasValue(100);
    }

    /** Réponse perdue : l'argent est peut-être parti. Même référence renvoyée, jamais de recrédit à l'aveugle. */
    @Test
    void lostWithdrawalAnswerNeverLeadsToASecondPayout() {
        String taken = "{\"code\":\"422\",\"errors\":{\"reference\":[\"The reference has already been taken.\"]}}";
        answer(500, "{}");
        answer(422, taken); // le premier envoi avait abouti
        InitResult r = provider().initiatePayout(WITHDRAWAL);
        String ref = calls.get(0).body().get("reference").asText();
        assertThat(calls).hasSize(2);
        assertThat(calls.get(1).body().get("reference").asText()).isEqualTo(ref);
        assertThat(r.providerReference()).isEqualTo(ref);

        answer(500, "{}");
        answer(500, "{}");
        assertThat(provider().initiatePayout(WITHDRAWAL).providerReference()).isEqualTo(ref);

        answer(500, "{}");
        answer(201, transfer("trf.abc", "processing", 9_900)); // le premier envoi n'avait pas abouti
        assertThat(provider().initiatePayout(WITHDRAWAL).providerReference()).isEqualTo("trf.abc");

        // la notification porte notre référence : le retrait resté « inconnu » est retrouvé
        assertThat(webhook(evt("transfer.complete", "{\"reference\":\"trf.abc\",\"merchant_reference\":\"" + ref
                + "\",\"amount\":9900,\"status\":\"complete\"}")).merchantReference()).isEqualTo(ref);
    }

    @Test
    void closedWithdrawalChannelIsExplained() {
        answer(422, "{\"message\":\"x\",\"errors\":{\"channel\":[\"The selected channel is invalid.\"]}}");
        assertThatThrownBy(() -> provider().initiatePayout(WITHDRAWAL))
                .isInstanceOfSatisfying(ProviderException.class, e -> assertThat(e.reason()).contains("ne sont pas ouverts"));
    }

    @Test
    void withdrawalRefusedForInsufficientMerchantBalance() {
        answer(422, "{\"message\":\"Insufficient balance\"}");
        assertThatThrownBy(() -> provider().initiatePayout(WITHDRAWAL))
                .isInstanceOfSatisfying(ProviderException.class, e -> {
                    assertThat(e.refused()).isTrue();
                    assertThat(e.reason()).isEqualTo("Insufficient balance");
                });
        assertThat(calls).hasSize(1);
    }

    @Test
    void rateLimitIsReported() {
        answer(429, "{}");
        assertThatThrownBy(() -> provider().checkStatus(Kind.COLLECTION, "trx.abc"))
                .isInstanceOf(RateLimitedException.class);
    }

    // ---------- Notifications et vérification ----------

    private ProviderEvent webhook(String body) {
        return provider().verifyAndParse(
                Map.of(NotchPayPaymentProvider.SIGNATURE_HEADER, Hashing.hmacSha256Hex("hsk_test_c", body)), body);
    }

    private static String evt(String type, String data) {
        return "{\"id\":\"evt_1\",\"type\":\"" + type + "\",\"data\":" + data + "}";
    }

    @Test
    void signedWebhookAndStatusCheckGiveTheSameEvent() {
        ProviderEvent w = webhook(evt("payment.complete",
                "{\"reference\":\"trx.abc\",\"amount\":10000,\"status\":\"complete\"}"));
        answer(200, payment("trx.abc", "complete", 10_000));
        ProviderEvent v = provider().checkStatus(Kind.COLLECTION, "trx.abc").orElseThrow();
        assertThat(v).isEqualTo(w);
        assertThat(w.outcome()).isEqualTo(Outcome.SUCCEEDED);
        assertThat(w.amount()).isEqualTo(10_000);
        assertThat(w.fee()).isEqualTo(250); // 2,5 % : calculé, l'API ne le communique pas
    }

    @Test
    void forgedOrMissingSignatureIsRejected() {
        String body = evt("payment.complete", "{\"reference\":\"trx.abc\",\"amount\":10000}");
        assertThatThrownBy(() -> provider().verifyAndParse(Map.of(), body)).isInstanceOf(InvalidSignatureException.class);
        assertThatThrownBy(() -> provider().verifyAndParse(Map.of(NotchPayPaymentProvider.SIGNATURE_HEADER,
                Hashing.hmacSha256Hex("other", body)), body)).isInstanceOf(InvalidSignatureException.class);
    }

    @Test
    void failuresCarryTheirReason() {
        ProviderEvent t = webhook(evt("transfer.failed", "{\"reference\":\"kifaa-po-1\",\"amount\":9900,"
                + "\"status\":\"failed\",\"failure_reason\":\"Account 237690000000 blocked\"}"));
        assertThat(t.outcome()).isEqualTo(Outcome.FAILED);
        assertThat(t.feeMode()).isEqualTo("ADD_ON");
        assertThat(t.reason()).isEqualTo("Account ###### blocked");
        assertThat(webhook(evt("payment.expired", "{\"reference\":\"trx.abc\",\"amount\":100,\"status\":\"expired\"}"))
                .reason()).isEqualTo("délai de confirmation dépassé");
    }

    @Test
    void informativeOrInconsistentEventsNeverMoveMoney() {
        assertThat(webhook(evt("payment.created", "{\"reference\":\"trx.abc\",\"amount\":100}")).outcome())
                .isEqualTo(Outcome.PENDING);
        assertThat(webhook(evt("payment.complete", "{\"reference\":\"trx.abc\",\"amount\":100,\"status\":\"failed\"}"))
                .outcome()).isEqualTo(Outcome.UNKNOWN);
        answer(200, payment("trx.abc", "processing", 100));
        assertThat(provider().checkStatus(Kind.COLLECTION, "trx.abc")).isEmpty();
        answer(200, payment("trx.OTHER", "complete", 100));
        assertThat(provider().checkStatus(Kind.COLLECTION, "trx.abc")).isEmpty();
    }

    /** Une opération de test ne doit jamais créditer un solde réel. */
    @Test
    void sandboxEventIsNeverAcceptedInLive() {
        NotchPayPaymentProvider live = new NotchPayPaymentProvider(cfg("pk.a", "sk.b", "h"), env(false), MAPPER, "http://127.0.0.1:1");
        String body = evt("payment.complete", "{\"reference\":\"trx.a\",\"amount\":100,\"status\":\"complete\",\"sandbox\":true}");
        assertThat(live.verifyAndParse(Map.of(NotchPayPaymentProvider.SIGNATURE_HEADER, Hashing.hmacSha256Hex("h", body)), body)
                .outcome()).isEqualTo(Outcome.UNKNOWN);
    }

    @Test
    void cancelledIsAFailureInBothSpellings() {
        for (String t : new String[]{"payment.cancelled", "payment.canceled", "transfer.cancelled"}) {
            assertThat(webhook(evt(t, "{\"reference\":\"trx.abc\",\"amount\":100}")).outcome()).isEqualTo(Outcome.FAILED);
        }
    }

    @Test
    void phoneNumbersAreCompletedWithTheCountryCode() {
        NotchPayPaymentProvider p = provider();
        for (String s : new String[]{"670000000", "+670000000", "237670000000", "+237 670 00 00 00", "00237670000000"}) {
            assertThat(p.msisdn(s)).isEqualTo("+237670000000");
        }
    }

    @Test
    void logsMaskNumbers() {
        assertThat(NotchPayPaymentProvider.forLog("{\"phone\":\"237670000000\"}")).doesNotContain("670000000");
        assertThat(NotchPayPaymentProvider.safeCheckoutUrl("javascript:alert(1)")).isNull();
    }
}
