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
 *       floor/cap, arrondi au FCFA supérieur (à confirmer avec SasPay).</li>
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
        // checkout_url non vide (cas normal d'Orange Money, et possible pour tout réseau selon le routage SasPay) :
        // AUCUNE demande n'arrive sur le téléphone, le client doit ouvrir cette page, sinon le paiement n'a jamais lieu.
        String rawCheckout = text(res, "checkout_url");
        String checkoutUrl = safeCheckoutUrl(rawCheckout);
        if (rawCheckout != null && !rawCheckout.isBlank() && checkoutUrl == null) {
            // Page annoncée mais adresse non https : ni lien douteux montré au client, ni « attendez la demande sur votre
            // téléphone » (elle n'arriverait jamais). Le paiement est refusé et rien n'est enregistré chez KIFAA.
            log.warn("SasPay softpay: checkout_url rejected (not https)");
            throw new ProviderException("SasPay checkout_url not https", true, null);
        }
        if (checkoutUrl != null) {
            return new InitResult(id, "Ouvrez la page de paiement sécurisée de l'opérateur pour finaliser le paiement de "
                    + r.amount() + " " + cfg.currency() + ".", checkoutUrl);
        }
        // Demande poussée sur le téléphone ; si elle n'apparaît pas, le client valide via le menu USSD de son opérateur.
        String ussd = UssdCodes.forMethod(r.method());
        return new InitResult(id, "Une demande de confirmation de " + r.amount() + " " + cfg.currency() + " est envoyée au "
                + r.payer().phone() + " : saisissez votre code secret Mobile Money pour valider."
                + (ussd == null ? "" : " Si rien ne s'affiche, composez " + ussd + " sur ce téléphone, puis validez le paiement."),
                null, ussd);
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
        return parseNode(root);
    }

    private ProviderEvent parseNode(JsonNode root) {
        String event = text(root, "event");
        JsonNode data = root.get("data");
        String id = data == null ? null : text(data, "id");
        if ("webhook.test".equals(event) && id == null) {
            // Événement de test déclenché depuis le tableau de board : signature valide, aucune transaction derrière.
            String testId = "test-" + java.util.UUID.randomUUID();
            return new ProviderEvent(testId + ":" + event, testId, Outcome.PENDING, -1);
        }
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
                ? text(data, "amount") : text(data, "requested_amount")), feeAmount(feeField),
                netAmount(text(data, "net_amount")), optionalAmount(chargedField), text(data, "fee_charge_mode"));
    }

    // ---------- Vérification active (filet de sécurité des notifications) ----------

    /**
     * GET /payments/{id}/verify/ ou /payouts/{id}/verify/ : SasPay revérifie l'état réel auprès de l'opérateur tant que
     * l'opération est PENDING. Le statut final est converti en événement transaction.success / failed / cancelled portant
     * le même identifiant que la notification correspondante (« id:événement ») : une opération n'est traitée qu'une fois,
     * quel que soit le canal arrivé en premier.
     */
    @Override
    public java.util.Optional<ProviderEvent> checkStatus(Kind kind, String providerReference) {
        if (!enabled() || providerReference == null || !providerReference.matches("^[A-Za-z0-9-]{8,64}$")) {
            return java.util.Optional.empty();
        }
        String path = (kind == Kind.PAYOUT ? "/payouts/" : "/payments/") + providerReference + "/verify/";
        String raw;
        try {
            raw = http.get().uri(path).retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 429) {
                throw new RateLimitedException("SasPay rate limit", e);
            }
            log.warn("SasPay verify {} -> HTTP {} {}", kind, e.getStatusCode().value(), forLog(e.getResponseBodyAsString()));
            return java.util.Optional.empty(); // 404 / 401 / 403 : rien à conclure, rapprochement manuel si cela dure
        } catch (Exception e) {
            log.warn("SasPay verify {} unreachable: {}", kind, e.toString());
            return java.util.Optional.empty();
        }
        return fromVerify(kind, providerReference, raw);
    }

    /** Réponse de /verify/ → événement final, ou vide (en cours, illisible, ou opération différente de celle demandée). */
    java.util.Optional<ProviderEvent> fromVerify(Kind kind, String providerReference, String raw) {
        JsonNode data;
        try {
            JsonNode root = mapper.readTree(raw);
            data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
        } catch (Exception e) {
            log.warn("SasPay verify {}: unreadable response", kind);
            return java.util.Optional.empty();
        }
        String status = text(data, "status");
        String event = status == null ? null : switch (status) {
            case "SUCCESS" -> "transaction.success";
            case "FAILED" -> "transaction.failed";
            case "CANCELLED" -> "transaction.cancelled";
            default -> null; // PENDING (ou statut inconnu) : rien à conclure pour l'instant
        };
        if (event == null || !providerReference.equals(text(data, "id"))) {
            return java.util.Optional.empty();
        }
        var root = mapper.createObjectNode();
        root.put("event", event);
        root.set("data", data);
        return java.util.Optional.of(parseNode(root));
    }

    // ---------- Rapprochement : argent reçu chez SasPay ----------

    /** Encaissement réussi chez SasPay (GET /transactions/), avec l'événement de succès correspondant. */
    public record ReceivedTransaction(String id, String reference, long amount, String phone, String transactionType,
                                      java.time.Instant createdAt, ProviderEvent event) {
    }

    /**
     * Encaissements réussis (INBOUND, SUCCESS) créés depuis {@code since} : GET /transactions/ (pagination par curseur,
     * 200 par page, 5 pages au plus). Liste vide si SasPay est injoignable : rien n'est jamais déduit d'une absence.
     */
    public java.util.List<ReceivedTransaction> receivedSince(java.time.Instant since) {
        java.util.List<ReceivedTransaction> out = new java.util.ArrayList<>();
        if (!enabled()) {
            return out;
        }
        String cursor = null;
        for (int page = 0; page < 5; page++) {
            String c = cursor;
            String raw;
            try {
                raw = http.get().uri(u -> {
                    var b = u.path("/transactions/").queryParam("status", "SUCCESS").queryParam("flow_direction", "INBOUND")
                            .queryParam("created_at__gte", since.toString()).queryParam("page_size", 200);
                    return (c == null ? b : b.queryParam("cursor", c)).build();
                }).retrieve().body(String.class);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 429) {
                    throw new RateLimitedException("SasPay rate limit", e);
                }
                log.warn("SasPay transactions list -> HTTP {} {}", e.getStatusCode().value(), forLog(e.getResponseBodyAsString()));
                return out;
            } catch (Exception e) {
                log.warn("SasPay transactions list unreachable: {}", e.toString());
                return out;
            }
            cursor = parseReceivedPage(raw, out);
            if (cursor == null) {
                break;
            }
        }
        return out;
    }

    /** Lit une page de GET /transactions/ ; renvoie le curseur de la page suivante (ou null). */
    String parseReceivedPage(String raw, java.util.List<ReceivedTransaction> out) {
        try {
            JsonNode root = mapper.readTree(raw);
            JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
            JsonNode results = data.get("results");
            if (results != null && results.isArray()) {
                for (JsonNode t : results) {
                    received(t).ifPresent(out::add);
                }
            }
            String next = text(data, "next");
            if (next == null || next.isBlank()) {
                return null;
            }
            var m = java.util.regex.Pattern.compile("[?&]cursor=([^&]+)").matcher(next);
            return m.find() ? java.net.URLDecoder.decode(m.group(1), java.nio.charset.StandardCharsets.UTF_8) : null;
        } catch (Exception e) {
            log.warn("SasPay transactions list: unreadable response");
            return null;
        }
    }

    /**
     * GET /transactions/{id}/ : la transaction n'est retenue que si SasPay la donne RÉUSSIE et ENTRANTE. Sert au
     * rattachement manuel : un identifiant saisi par un administrateur n'a d'effet que confirmé par SasPay.
     */
    public java.util.Optional<ReceivedTransaction> receivedTransaction(String id) {
        if (!enabled() || id == null || !id.matches("^[A-Za-z0-9-]{8,64}$")) {
            return java.util.Optional.empty();
        }
        try {
            String raw = http.get().uri("/transactions/" + id + "/").retrieve().body(String.class);
            JsonNode root = mapper.readTree(raw);
            JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
            return id.equals(text(data, "id")) ? received(data) : java.util.Optional.empty();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 429) {
                throw new RateLimitedException("SasPay rate limit", e);
            }
            log.warn("SasPay transaction {} -> HTTP {}", id, e.getStatusCode().value());
            return java.util.Optional.empty();
        } catch (Exception e) {
            log.warn("SasPay transaction {} unavailable: {}", id, e.toString());
            return java.util.Optional.empty();
        }
    }

    private java.util.Optional<ReceivedTransaction> received(JsonNode t) {
        String id = text(t, "id");
        if (id == null || !"SUCCESS".equals(text(t, "status"))
                || (text(t, "flow_direction") != null && !"INBOUND".equals(text(t, "flow_direction")))) {
            return java.util.Optional.empty();
        }
        var root = mapper.createObjectNode();
        root.put("event", "transaction.success");
        root.set("data", t);
        ProviderEvent ev = parseNode(root);
        java.time.Instant created = null;
        try {
            created = text(t, "created_at") == null ? null : java.time.OffsetDateTime.parse(text(t, "created_at")).toInstant();
        } catch (Exception ignored) {
            // date illisible : laissée vide
        }
        return java.util.Optional.of(new ReceivedTransaction(id, text(t, "reference"), ev.amount(),
                text(t, "operation_msisdn"), text(t, "transaction_type"), created, ev));
    }

    /** Page de paiement de l'opérateur : https uniquement, sinon ignorée (jamais de lien arbitraire montré au client). */
    static String safeCheckoutUrl(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            URI u = URI.create(url.trim());
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null ? u.toString() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * GET /transactions/{id}/ : motif de l'échec (attempts[].error_message, à défaut status_logs[].reason), le plus récent
     * d'abord. Ne lève jamais d'exception : un motif manquant ne doit pas empêcher d'enregistrer l'échec.
     */
    @Override
    public java.util.Optional<String> failureReason(String providerReference) {
        if (!enabled() || providerReference == null || !providerReference.matches("^[A-Za-z0-9-]{8,64}$")) {
            return java.util.Optional.empty();
        }
        try {
            String raw = http.get().uri("/transactions/" + providerReference + "/").retrieve().body(String.class);
            java.util.Optional<String> reason = reasonFrom(raw);
            log.info("SasPay transaction {} failed: {}", providerReference, reason.map(SasPayPaymentProvider::forLog).orElse("(no reason given)"));
            return reason;
        } catch (Exception e) {
            log.warn("SasPay failure reason for {} unavailable: {}", providerReference, e.toString());
            return java.util.Optional.empty();
        }
    }

    java.util.Optional<String> reasonFrom(String raw) {
        try {
            JsonNode root = mapper.readTree(raw);
            JsonNode data = root.has("data") && root.get("data").isObject() ? root.get("data") : root;
            for (String[] path : new String[][]{{"attempts", "error_message"}, {"status_logs", "reason"}}) {
                JsonNode arr = data.get(path[0]);
                if (arr != null && arr.isArray()) {
                    for (int i = arr.size() - 1; i >= 0; i--) {
                        String t = text(arr.get(i), path[1]);
                        if (t != null && !t.isBlank()) {
                            return java.util.Optional.of(t.trim());
                        }
                    }
                }
            }
            String direct = text(data, "error_message");
            return direct == null || direct.isBlank() ? java.util.Optional.empty() : java.util.Optional.of(direct.trim());
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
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
            if (e.getStatusCode().value() == 429) {
                log.warn("SasPay {} -> HTTP 429 (rate limit)", path);
                throw new RateLimitedException("SasPay rate limit", e);
            }
            boolean refused = e.getStatusCode().is4xxClientError();
            log.warn("SasPay {} -> HTTP {} {}", path, e.getStatusCode().value(), forLog(e.getResponseBodyAsString()));
            throw new ProviderException("SasPay HTTP " + e.getStatusCode().value() + errorCode(e.getResponseBodyAsString()),
                    refused, e, refused ? errorMessage(e.getResponseBodyAsString()) : null);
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

    /** Message lisible d'un refus SasPay (« message », à défaut « detail »), numéros masqués, 300 caractères au plus. */
    String errorMessage(String body) {
        try {
            JsonNode n = mapper.readTree(body);
            for (String f : new String[]{"message", "detail", "error"}) {
                JsonNode v = n.path(f);
                if (v.isTextual() && !v.asText().isBlank()) {
                    return forLog(v.asText().trim());
                }
            }
        } catch (Exception ignored) {
            // corps non JSON
        }
        return null;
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

    /*
     * Commission SasPay : un pourcentage (ex. 3,5 % en encaissement), donc souvent avec centimes (35,35 sur 1 010 FCFA),
     * alors que KIFAA tient ses comptes en FCFA entiers. Arrondi prudent et cohérent : commission au FCFA supérieur,
     * net reçu au FCFA inférieur (35,35 / 974,65 → 36 / 974 : la somme reste égale au montant). Les livres KIFAA ne
     * surestiment jamais l'argent réellement reçu ; l'écart (< 1 FCFA par opération) reste en faveur de KIFAA sur le
     * solde SasPay. Le montant demandé et le montant débité, toujours entiers, restent contrôlés strictement.
     */
    static Long feeAmount(String value) {
        return value == null ? null : rounded(value, java.math.RoundingMode.CEILING);
    }

    static Long netAmount(String value) {
        return value == null ? null : rounded(value, java.math.RoundingMode.FLOOR);
    }

    private static long rounded(String value, java.math.RoundingMode mode) {
        try {
            BigDecimal v = new BigDecimal(value.trim());
            return v.signum() < 0 ? -1 : v.setScale(0, mode).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return -1;
        }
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
        if (rates != null && rates.isObject() && rates.has("data")) {
            rates = rates.get("data"); // réponse réelle de SasPay : {"success": true, "data": [ ... ]}
        }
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
                BigDecimal minFee = dec(t, "min_fee"); // commission minimale appliquée par SasPay
                if (minFee != null && fee.compareTo(minFee) < 0) {
                    fee = minFee;
                }
                BigDecimal floor = dec(t, "floor_amount");
                BigDecimal cap = dec(t, "cap_amount");
                if (floor != null && fee.compareTo(floor) < 0) {
                    fee = floor;
                }
                if (cap != null && fee.compareTo(cap) > 0) {
                    fee = cap;
                }
                // même arrondi que la commission réelle lue dans la notification (FCFA supérieur)
                return java.util.OptionalLong.of(fee.setScale(0, java.math.RoundingMode.CEILING).longValueExact());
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
