package com.kifaa.payment.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Agrégateur SasPay — MTN MoMo et Orange Money (documentation : https://docs.saspay.me).
 *
 * <ul>
 *   <li>Collecte : POST /payments/softpay/ (push USSD sur le téléphone, ou checkout_url à ouvrir).</li>
 *   <li>Décaissement : POST /payouts/initialize/ (IP du serveur à déclarer dans le tableau de bord SasPay).</li>
 *   <li>Frais : fee_charge_mode = DEDUCTED est demandé pour la collecte (le client paie exactement le montant, SasPay
 *       prélève sa commission sur le montant reversé) et pour le décaissement (SasPay débite le montant demandé et le
 *       bénéficiaire reçoit montant - commission). SasPay n'honore ce champ que si l'option « Autoriser le choix du mode de
 *       frais par l'API » est active sur le compte : le mode réellement appliqué est relu dans chaque notification.</li>
 *   <li>Commission réelle : champs fee / net_amount / charged / fee_charge_mode de la notification transaction.*.</li>
 *   <li>Estimation d'un décaissement : grille GET /pricing/my-rates/ (tranche min_amount..max_amount, percent, fixed,
 *       floor_amount, cap_amount) ; la formule n'est pas publiée par SasPay : montant × percent / 100 + fixed, borné par
 *       floor/cap, arrondi au FCFA (à confirmer avec SasPay).</li>
 *   <li>Notifications : URL configurée dans le tableau de bord SasPay ; en-têtes X-Webhook-Signature
 *       (HMAC-SHA256 hex de « {timestamp}.{corps brut} ») et X-Webhook-Timestamp (tolérance 300 s).</li>
 * </ul>
 *
 * SÉCURITÉ : chez SasPay l'environnement dépend de l'URL appelée, pas du préfixe de clé (une clé sk_test_
 * envoyée à api.saspay.me déplace de l'argent réel). Le démarrage est donc refusé si URL, clé et
 * environnement Kifaa ne concordent pas : SANDBOX ⇔ sandbox-api.saspay.me + sk_test_ ; LIVE ⇔ api.saspay.me + sk_live_.
 */
@Component
public class SasPayPaymentProvider implements PaymentProviderAdapter {

    public static final String CODE = "SASPAY";
    static final String SANDBOX_HOST = "sandbox-api.saspay.me";
    static final String LIVE_HOST = "api.saspay.me";
    static final String SIGNATURE_HEADER = "x-webhook-signature";
    static final String TIMESTAMP_HEADER = "x-webhook-timestamp";
    static final long TIMESTAMP_TOLERANCE_SECONDS = 300;

    /** Moyen Kifaa → préfixe du code réseau SasPay (code complet : préfixe_pays, ex. mtn_cm). */
    private static final Map<String, String> NETWORK_PREFIX = Map.of("MTN_MOMO", "mtn", "ORANGE_MONEY", "orange");

    private static final Logger log = LoggerFactory.getLogger(SasPayPaymentProvider.class);

    private final KifaaProperties.SasPay cfg;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final RestClient http;

    public SasPayPaymentProvider(KifaaProperties props, AppEnvironment env, ObjectMapper mapper, Clock clock) {
        this.cfg = props.payments().saspay();
        this.mapper = mapper;
        this.clock = clock;
        if (!isConfigured(cfg)) {
            this.http = null;
            return;
        }
        validate(cfg, env);
        Duration timeout = Duration.ofSeconds(cfg.timeoutSeconds() > 0 ? cfg.timeoutSeconds() : 20);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(timeout);
        this.http = RestClient.builder()
                .baseUrl(stripTrailingSlash(cfg.baseUrl()))
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + cfg.apiKey())
                .build();
        log.info("SasPay enabled: host={} env={} country={} currency={}",
                URI.create(cfg.baseUrl()).getHost(), env.financial(), cfg.country(), cfg.currency());
    }

    private static boolean isConfigured(KifaaProperties.SasPay c) {
        return c != null && c.enabled();
    }

    static void validate(KifaaProperties.SasPay c, AppEnvironment env) {
        if (blank(c.apiKey()) || blank(c.webhookSecret()) || blank(c.baseUrl())) {
            throw new IllegalStateException("KIFAA_SASPAY_API_KEY, KIFAA_SASPAY_WEBHOOK_SECRET and KIFAA_SASPAY_BASE_URL are required");
        }
        URI uri = URI.create(c.baseUrl());
        if (!"https".equals(uri.getScheme())) {
            throw new IllegalStateException("KIFAA_SASPAY_BASE_URL must use https");
        }
        String expectedHost = env.isSandbox() ? SANDBOX_HOST : LIVE_HOST;
        String expectedKey = env.isSandbox() ? "sk_test_" : "sk_live_";
        if (!expectedHost.equals(uri.getHost())) {
            throw new IllegalStateException("SasPay host " + uri.getHost() + " is not allowed in " + env.financial()
                    + " environment (expected " + expectedHost + ")");
        }
        if (!c.apiKey().startsWith(expectedKey)) {
            throw new IllegalStateException("SasPay API key must start with " + expectedKey + " in " + env.financial()
                    + " environment");
        }
        if (c.country() == null || !c.country().matches("^[A-Z]{2}$") || c.currency() == null
                || !c.currency().matches("^[A-Z]{3}$")) {
            throw new IllegalStateException("KIFAA_SASPAY_COUNTRY (ISO-2) and KIFAA_SASPAY_CURRENCY (ISO-3) are required");
        }
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public Set<String> methods() {
        return NETWORK_PREFIX.keySet();
    }

    @Override
    public boolean enabled() {
        return http != null;
    }

    // ---------- Collecte ----------

    @Override
    public InitResult initiateCollection(CollectionRequest r) {
        Map<String, Object> customer = new LinkedHashMap<>();
        customer.put("email", r.payer().email());
        customer.put("first_name", r.payer().firstName());
        customer.put("last_name", r.payer().lastName());
        customer.put("phone", r.payer().phone());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", decimal(r.amount()));
        body.put("currency", cfg.currency());
        body.put("country", cfg.country());
        body.put("network", network(r.method()));
        // Corps identique d'une tentative à l'autre (même Idempotency-Key ⇒ même corps, sinon 409 chez SasPay) :
        // la référence Kifaa, régénérée si la tentative précédente a échoué, n'y figure donc pas.
        body.put("description", "Paiement Kifaa");
        body.put("fee_charge_mode", "DEDUCTED");
        body.put("customer", customer);
        body.put("metadata", Map.of("kifaa_request", r.idempotencyKey()));

        JsonNode res = post("/payments/softpay/", "pay-" + r.idempotencyKey(), body);
        String id = text(res, "id");
        String checkoutUrl = text(res, "checkout_url");
        String instructions = checkoutUrl != null && !checkoutUrl.isBlank()
                ? "Finalisez le paiement sur la page sécurisée : " + checkoutUrl
                : "Confirmez le paiement de " + r.amount() + " " + cfg.currency() + " sur votre téléphone ("
                  + r.payer().phone() + ") en saisissant votre code secret.";
        return new InitResult(id, instructions);
    }

    // ---------- Décaissement ----------

    @Override
    public InitResult initiatePayout(PayoutRequest r) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", decimal(r.amount()));
        body.put("currency", cfg.currency());
        body.put("country", cfg.country());
        body.put("method", network(r.method()));
        body.put("description", "Retrait Kifaa");
        body.put("fee_charge_mode", "DEDUCTED");
        body.put("customer", Map.of("phone", r.destinationAccount()));
        body.put("recipient", Map.of("msisdn", r.destinationAccount()));
        body.put("metadata", Map.of("kifaa_request", r.idempotencyKey()));

        JsonNode res = post("/payouts/initialize/", "po-" + r.idempotencyKey(), body);
        return new InitResult(text(res, "id"), "Retrait transmis à l'opérateur.");
    }

    // ---------- Notifications ----------

    @Override
    public ProviderEvent verifyAndParse(Map<String, String> headers, String rawBody) {
        if (!enabled()) {
            throw new InvalidSignatureException("SasPay not configured");
        }
        String signature = headers.get(SIGNATURE_HEADER);
        String timestamp = headers.get(TIMESTAMP_HEADER);
        if (signature == null || timestamp == null || rawBody == null) {
            throw new InvalidSignatureException("Missing SasPay signature headers");
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new InvalidSignatureException("Invalid SasPay timestamp");
        }
        long now = clock.instant().getEpochSecond();
        if (Math.abs(now - ts) > TIMESTAMP_TOLERANCE_SECONDS) {
            throw new InvalidSignatureException("SasPay timestamp outside tolerance");
        }
        String expected = Hashing.hmacSha256Hex(cfg.webhookSecret(), timestamp.trim() + "." + rawBody);
        if (!Hashing.constantTimeEquals(signature.trim().toLowerCase(Locale.ROOT), expected)) {
            throw new InvalidSignatureException("Invalid SasPay signature");
        }
        return parse(rawBody);
    }

    ProviderEvent parse(String rawBody) {
        JsonNode root;
        try {
            root = mapper.readTree(rawBody);
        } catch (Exception e) {
            throw new InvalidSignatureException("Malformed SasPay event");
        }
        String event = text(root, "event");
        JsonNode data = root.get("data");
        String id = data == null ? null : text(data, "id");
        if (event == null || id == null) {
            throw new InvalidSignatureException("Malformed SasPay event");
        }
        String status = text(data, "status");
        Outcome outcome = switch (event) {
            // Contrôle croisé événement / statut : toute incohérence part en rapprochement manuel.
            case "transaction.success" -> "SUCCESS".equals(status) ? Outcome.SUCCEEDED : Outcome.UNKNOWN;
            case "transaction.failed", "transaction.cancelled" ->
                    "FAILED".equals(status) || "CANCELLED".equals(status) ? Outcome.FAILED : Outcome.UNKNOWN;
            default -> Outcome.PENDING; // transaction.created, webhook.test, settlement.*, wallet_transfer.* : informatif
        };
        // SasPay ne fournit pas d'identifiant d'événement : (transaction, type d'événement) est unique.
        String feeField = text(data, "fee") != null ? text(data, "fee") : text(data, "client_fee");
        String chargedField = text(data, "charged") != null ? text(data, "charged") : text(data, "debited_amount");
        return new ProviderEvent(id + ":" + event, id, outcome, wholeAmount(text(data, "amount") != null
                ? text(data, "amount") : text(data, "requested_amount")), optionalAmount(feeField),
                optionalAmount(text(data, "net_amount")), optionalAmount(chargedField), text(data, "fee_charge_mode"));
    }

    // ---------- Outils ----------

    /** Réponse d'erreur pour les journaux : tronquée, numéros (téléphone, carte, compte) masqués. */
    static String forLog(String body) {
        if (body == null) {
            return "";
        }
        String s = body.replaceAll("[0-9]{6,}", "######");
        return s.length() > 300 ? s.substring(0, 300) + "..." : s;
    }

    private JsonNode post(String path, String idempotencyKey, Map<String, Object> body) {
        String raw;
        try {
            raw = http.post().uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey)
                    .body(body)
                    .retrieve()
                    .body(String.class);
        } catch (RestClientResponseException e) {
            boolean refused = e.getStatusCode().is4xxClientError();
            log.warn("SasPay {} -> HTTP {} {}", path, e.getStatusCode().value(), forLog(e.getResponseBodyAsString()));
            throw new ProviderException("SasPay HTTP " + e.getStatusCode().value() + errorCode(e.getResponseBodyAsString()),
                    refused, e);
        } catch (Exception e) {
            log.warn("SasPay {} unreachable: {}", path, e.toString());
            throw new ProviderException("SasPay unreachable", false, e);
        }
        try {
            JsonNode root = mapper.readTree(raw);
            JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
            if (text(data, "id") == null) {
                throw new IllegalStateException("no id");
            }
            return data;
        } catch (Exception e) {
            throw new ProviderException("Unexpected SasPay response", false, e);
        }
    }

    private String errorCode(String body) {
        try {
            JsonNode n = mapper.readTree(body);
            for (String f : new String[]{"code", "error", "detail"}) {
                JsonNode v = n.path(f);
                if (v.isTextual()) {
                    return " " + v.asText();
                }
            }
        } catch (Exception ignored) {
            // corps non JSON
        }
        return "";
    }

    String network(String method) {
        String prefix = NETWORK_PREFIX.get(method);
        if (prefix == null) {
            throw new IllegalArgumentException("Method not supported by SasPay: " + method);
        }
        return prefix + "_" + cfg.country().toLowerCase(Locale.ROOT);
    }

    /** SasPay attend des montants décimaux en chaîne ("1000.00"). Les montants Kifaa sont entiers (FCFA). */
    static String decimal(long amount) {
        return BigDecimal.valueOf(amount).setScale(2).toPlainString();
    }

    /** null si absent ; -1 si illisible (le montant incohérent part alors en rapprochement manuel). */
    static Long optionalAmount(String value) {
        return value == null ? null : wholeAmount(value);
    }

    // ---------- Grille tarifaire (estimation d'un décaissement) ----------

    private volatile JsonNode ratesCache;
    private volatile long ratesFetchedAt;
    private static final long RATES_TTL_MS = 10 * 60 * 1000L;

    @Override
    public java.util.OptionalLong estimatePayoutFee(String method, long amount) {
        if (!enabled()) {
            return java.util.OptionalLong.empty();
        }
        try {
            JsonNode rates = rates();
            return payoutFeeFromRates(rates, network(method), amount);
        } catch (Exception e) {
            log.warn("SasPay rates unavailable: {}", e.toString());
            return java.util.OptionalLong.empty();
        }
    }

    private JsonNode rates() throws Exception {
        long now = System.currentTimeMillis();
        if (ratesCache == null || now - ratesFetchedAt > RATES_TTL_MS) {
            String raw = http.get().uri("/pricing/my-rates/").retrieve().body(String.class);
            ratesCache = mapper.readTree(raw);
            ratesFetchedAt = now;
        }
        return ratesCache;
    }

    /** Applique la tranche de la grille SasPay correspondant au réseau et au montant (sens « payout »). */
    static java.util.OptionalLong payoutFeeFromRates(JsonNode rates, String networkCode, long amount) {
        if (rates == null || !rates.isArray()) {
            return java.util.OptionalLong.empty();
        }
        for (JsonNode entry : rates) {
            if (!networkCode.equals(text(entry, "network_code"))) {
                continue;
            }
            JsonNode payout = entry.get("payout");
            if (payout == null || !payout.path("available").asBoolean(false) || !payout.path("tiers").isArray()) {
                return java.util.OptionalLong.empty();
            }
            BigDecimal a = BigDecimal.valueOf(amount);
            for (JsonNode t : payout.get("tiers")) {
                BigDecimal min = dec(t, "min_amount");
                BigDecimal max = dec(t, "max_amount");
                if ((min != null && a.compareTo(min) < 0) || (max != null && a.compareTo(max) > 0)) {
                    continue;
                }
                BigDecimal percent = dec(t, "percent");
                BigDecimal fixed = dec(t, "fixed");
                BigDecimal fee = a.multiply(percent == null ? BigDecimal.ZERO : percent).divide(BigDecimal.valueOf(100))
                        .add(fixed == null ? BigDecimal.ZERO : fixed);
                BigDecimal floor = dec(t, "floor_amount");
                BigDecimal cap = dec(t, "cap_amount");
                if (floor != null && fee.compareTo(floor) < 0) {
                    fee = floor;
                }
                if (cap != null && fee.compareTo(cap) > 0) {
                    fee = cap;
                }
                return java.util.OptionalLong.of(fee.setScale(0, java.math.RoundingMode.HALF_UP).longValueExact());
            }
            return java.util.OptionalLong.empty(); // montant hors des tranches publiées
        }
        return java.util.OptionalLong.empty();
    }

    private static BigDecimal dec(JsonNode n, String field) {
        String v = text(n, field);
        return v == null || v.isBlank() ? null : new BigDecimal(v.trim());
    }

    /** -1 si le montant n'est pas un entier exact : provoque un rapprochement manuel (montant incohérent). */
    static long wholeAmount(String value) {
        if (value == null) {
            return -1;
        }
        try {
            return new BigDecimal(value.trim()).stripTrailingZeros().longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return -1;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }
}
