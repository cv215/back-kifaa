package com.kifaa.payment.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Notch Pay — MTN MoMo et Orange Money (documentation : https://developer.notchpay.co).
 *
 * <ul>
 *   <li>Collecte : POST /payments (création) puis POST /payments/{reference} (canal cm.mtn / cm.orange + numéro) :
 *       le client reçoit la demande de confirmation sur son téléphone.</li>
 *   <li>Décaissement : POST /transfers (en-tête X-Grant = clé privée ; IP du serveur à autoriser chez Notch Pay).</li>
 *   <li>Frais : l'API ne communique aucun montant de frais. Ils sont calculés avec les taux publiés
 *       (https://notchpay.co/pricing), réglables : 2,5 % prélevés sur une collecte, 1 % ajouté à un transfert. Le client
 *       reçoit donc le plus grand montant tel que montant + frais ne dépasse pas le retrait demandé.</li>
 *   <li>Idempotence : pas d'en-tête dédié ; la référence envoyée est déterministe et un doublon est refusé (409 ou 422
 *       sur « reference »). Notch Pay ne permet PAS de relire une opération par notre référence (404 même si elle existe) :
 *       un retrait dont la réponse s'est perdue est donc renvoyé avec la même référence, jamais supposé absent.</li>
 *   <li>Notifications : x-notch-signature = HMAC-SHA256 (hex) du corps brut avec la clé de hachage (« Hash Key »).</li>
 * </ul>
 *
 * SÉCURITÉ : test et réel partagent la même adresse ; seules les clés les distinguent (« pk_test. »). Le démarrage est
 * refusé si les clés ne correspondent pas à l'environnement Kifaa.
 */
@Component
public class NotchPayPaymentProvider implements PaymentProviderAdapter {

    public static final String CODE = "NOTCHPAY";
    /** Transfert : les frais s'ajoutent au montant envoyé (le montant de l'événement est celui reçu par le bénéficiaire). */
    public static final String ADD_ON = "ADD_ON";
    static final String BASE_URL = "https://api.notchpay.co";
    static final String SIGNATURE_HEADER = "x-notch-signature";

    private static final Map<String, String> CHANNEL_SUFFIX = Map.of("MTN_MOMO", "mtn", "ORANGE_MONEY", "orange");
    private static final String REFERENCE_REGEX = "^[A-Za-z0-9._-]{4,100}$";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final Pattern TEST_KEY = Pattern.compile("^[a-z]+[._]test[._].*", Pattern.DOTALL);
    private static final Pattern USSD = Pattern.compile("[*#][0-9]+(?:\\*[0-9]+)*#");
    /** Code à composer si la demande n'apparaît pas sur le téléphone (Notch Pay peut en donner un autre dans sa réponse). */
    private static final Map<String, String> USSD_CODES = Map.of("MTN_MOMO", "*126#", "ORANGE_MONEY", "#150*50#");

    private static final Logger log = LoggerFactory.getLogger(NotchPayPaymentProvider.class);

    private final KifaaProperties.NotchPay cfg;
    private final ObjectMapper mapper;
    private final RestClient http;
    private final boolean sandbox;

    @Autowired
    public NotchPayPaymentProvider(KifaaProperties props, AppEnvironment env, ObjectMapper mapper) {
        this(props.payments().notchpay(), env, mapper, BASE_URL);
    }

    /** Adresse remplaçable uniquement par les tests (serveur local). */
    NotchPayPaymentProvider(KifaaProperties.NotchPay cfg, AppEnvironment env, ObjectMapper mapper, String baseUrl) {
        this.cfg = cfg;
        this.mapper = mapper;
        this.sandbox = env.isSandbox();
        if (cfg == null || !cfg.enabled()) {
            this.http = null;
            return;
        }
        validate(cfg, env);
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build());
        factory.setReadTimeout(Duration.ofSeconds(cfg.timeoutSeconds() > 0 ? cfg.timeoutSeconds() : 20));
        this.http = RestClient.builder().baseUrl(baseUrl).requestFactory(factory)
                .defaultHeader("Authorization", cfg.publicKey().trim())
                .build();
        log.info("Notch Pay enabled: env={} country={} currency={}", env.financial(), cfg.country(), cfg.currency());
    }

    static void validate(KifaaProperties.NotchPay c, AppEnvironment env) {
        if (blank(c.publicKey()) || blank(c.privateKey()) || blank(c.hashKey())) {
            throw new IllegalStateException(
                    "KIFAA_NOTCHPAY_PUBLIC_KEY, KIFAA_NOTCHPAY_PRIVATE_KEY and KIFAA_NOTCHPAY_HASH_KEY are required");
        }
        boolean testPublic = isTestKey(c.publicKey());
        boolean testPrivate = isTestKey(c.privateKey());
        if (env.isSandbox() ? !(testPublic && testPrivate)
                : testPublic || testPrivate || isTestKey(c.hashKey())) {
            throw new IllegalStateException("Notch Pay keys do not match the " + env.financial()
                    + " environment (test keys look like \"pk_test.…\", live keys do not)");
        }
        if (c.country() == null || !c.country().matches("^[A-Z]{2}$") || c.currency() == null
                || !c.currency().matches("^[A-Z]{3}$")) {
            throw new IllegalStateException(
                    "KIFAA_NOTCHPAY_COUNTRY (ISO-2) and KIFAA_NOTCHPAY_CURRENCY (ISO-3) are required");
        }
        if (!validPercent(c.collectionFeePercent()) || !validPercent(c.payoutFeePercent())) {
            throw new IllegalStateException("Notch Pay fee percentages must be between 0 and 50");
        }
    }

    /** Formats rencontrés : « pk_test.xxx » (compte réel vérifié) et « pk_test_xxx » (documentation). */
    static boolean isTestKey(String key) {
        return TEST_KEY.matcher(key.trim()).matches();
    }

    private static boolean validPercent(BigDecimal p) {
        return p != null && p.signum() >= 0 && p.compareTo(BigDecimal.valueOf(50)) <= 0;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public Set<String> methods() {
        return CHANNEL_SUFFIX.keySet();
    }

    @Override
    public boolean enabled() {
        return http != null;
    }

    // ---------- Collecte ----------

    @Override
    public InitResult initiateCollection(CollectionRequest r) {
        String phone = msisdn(r.payer().phone());
        Map<String, Object> customer = new LinkedHashMap<>();
        customer.put("name", (r.payer().firstName() + " " + r.payer().lastName()).trim());
        customer.put("email", r.payer().email());
        customer.put("phone", phone);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", r.amount());
        body.put("currency", cfg.currency());
        body.put("customer", customer);
        body.put("email", r.payer().email());
        body.put("phone", phone);
        body.put("description", "Paiement KIFAA");

        body.put("reference", r.kifaaReference());

        JsonNode root = send(HttpMethod.POST, "/payments", false, body); // rien n'est encore demandé au client
        Operation op = operation(node(Kind.COLLECTION, root), root, r.kifaaReference());
        try {
            JsonNode answer = send(HttpMethod.POST, "/payments/" + op.reference(), false,
                    Map.of("channel", channel(r.method()), "data", Map.of("phone", phone)));
            String code = ussdCode(r.method(), text(answer, "message"));
            return new InitResult(op.reference(), "Une demande de confirmation de " + r.amount() + " " + cfg.currency()
                    + " est envoyée au " + phone + " : saisissez votre code secret Mobile Money pour valider."
                    + " Si rien ne s'affiche, composez " + code + " sur ce téléphone, puis validez le paiement.", null, code);
        } catch (ProviderException e) {
            if (e.refused() || e instanceof RateLimitedException) {
                throw e;
            }
            // Réponse perdue : la demande est peut-être déjà sur le téléphone. Le paiement est conservé en attente (et suivi
            // par PaymentStatusJob) au lieu d'être oublié ; la page Notch Pay du MÊME paiement sert de secours.
            log.warn("Notch Pay charge {}: no answer, payment kept pending", op.reference());
            String code = ussdCode(r.method(), null);
            return new InitResult(op.reference(), "Si aucune demande n'arrive sur votre téléphone, composez " + code
                    + " ou ouvrez la page de paiement sécurisée pour finaliser le paiement de " + r.amount() + " "
                    + cfg.currency() + ".", op.checkoutUrl(), code);
        }
    }

    /** Code USSD donné par Notch Pay dans son message, sinon celui de l'opérateur ; null pour un moyen sans téléphone. */
    public static String ussdCode(String method, String message) {
        Matcher m = USSD.matcher(message == null ? "" : message);
        return m.find() ? m.group() : USSD_CODES.get(method);
    }

    // ---------- Décaissement ----------

    @Override
    public InitResult initiatePayout(PayoutRequest r) {
        long sent = r.amount() - payoutFee(r.amount());
        if (sent <= 0) {
            throw new ProviderException("Amount does not cover the Notch Pay fee", true, null);
        }
        String phone = msisdn(r.destinationAccount());
        Map<String, Object> beneficiary = new LinkedHashMap<>();
        beneficiary.put("name", blank(r.beneficiaryName()) || r.beneficiaryName().trim().length() < 2
                ? "Client KIFAA" : r.beneficiaryName().trim());
        beneficiary.put("account_number", phone);
        beneficiary.put("phone", phone);
        beneficiary.put("country", cfg.country());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount", sent);
        body.put("currency", cfg.currency());
        body.put("channel", channel(r.method()));
        body.put("recipient", beneficiary);
        body.put("description", "Retrait KIFAA");

        Operation op = transfer(body, reference("po", r.idempotencyKey(), r.method(), phone, sent));
        return new InitResult(op.reference(), "Retrait transmis à l'opérateur.");
    }

    @Override
    public OptionalLong estimatePayoutFee(String method, long amount) {
        return enabled() && CHANNEL_SUFFIX.containsKey(method)
                ? OptionalLong.of(payoutFee(amount)) : OptionalLong.empty();
    }

    /** Frais d'un retrait de {@code amount} : amount - plus grand envoi x tel que x + plafond(x × taux) ≤ amount. */
    long payoutFee(long amount) {
        BigDecimal rate = cfg.payoutFeePercent();
        long x = BigDecimal.valueOf(amount).multiply(HUNDRED)
                .divide(HUNDRED.add(rate), 0, RoundingMode.FLOOR).longValueExact();
        while (x > 0 && x + percentUp(x, rate) > amount) {
            x--;
        }
        return amount - x;
    }

    /** Pourcentage arrondi au FCFA supérieur (règle publiée pour les transferts ; prudente pour les collectes). */
    static long percentUp(long amount, BigDecimal percent) {
        return BigDecimal.valueOf(amount).multiply(percent).divide(HUNDRED, 0, RoundingMode.CEILING).longValueExact();
    }

    // ---------- Création sans doublon ----------

    private record Operation(String reference, String checkoutUrl) {
    }

    /**
     * Réponse perdue : ne JAMAIS recréditer le client à l'aveugle (l'argent est peut-être parti). La même demande est
     * renvoyée avec la MÊME référence : Notch Pay la crée si elle manquait, ou la refuse comme doublon si elle existe.
     * Dans le doute, le retrait reste en attente ; la notification (qui porte notre référence) ou la finance le clôture.
     */
    private Operation transfer(Map<String, Object> body, String ref) {
        body.put("reference", ref);
        try {
            JsonNode root = send(HttpMethod.POST, "/transfers", true, body);
            return operation(node(Kind.PAYOUT, root), root, ref);
        } catch (DuplicateException e) {
            return unknownPayout(ref);
        } catch (ProviderException e) {
            if (e.refused() || e instanceof RateLimitedException) {
                throw e.reason() != null && e.reason().toLowerCase(Locale.ROOT).contains("channel is invalid")
                        ? new ProviderException(e.getMessage(), true, e,
                                "les retraits vers ce moyen de paiement ne sont pas ouverts chez Notch Pay") : e;
            }
        }
        try {
            JsonNode root = send(HttpMethod.POST, "/transfers", true, body);
            return operation(node(Kind.PAYOUT, root), root, ref);
        } catch (ProviderException e) {
            return unknownPayout(ref); // doublon confirmé, ou toujours injoignable : le premier envoi a pu aboutir
        }
    }

    private static Operation unknownPayout(String ref) {
        log.warn("Notch Pay transfer {}: state unknown, payout kept pending", ref);
        return new Operation(ref, null);
    }

    private static Operation operation(JsonNode node, JsonNode root, String sentReference) {
        String ref = text(node, "reference");
        return new Operation(ref != null && ref.matches(REFERENCE_REGEX) ? ref : sentReference,
                safeCheckoutUrl(text(root, "authorization_url")));
    }

    /** Même demande (clé, moyen, numéro, montant) ⇒ même référence ; aucune donnée personnelle lisible. */
    static String reference(String kind, String idempotencyKey, String method, String account, long amount) {
        return "kifaa-" + kind + "-"
                + Hashing.sha256Hex(idempotencyKey + "|" + method + "|" + account + "|" + amount).substring(0, 32);
    }

    // ---------- Notifications ----------

    @Override
    public ProviderEvent verifyAndParse(Map<String, String> headers, String rawBody) {
        if (!enabled()) {
            throw new InvalidSignatureException("Notch Pay not configured");
        }
        String signature = headers.get(SIGNATURE_HEADER);
        if (signature == null || rawBody == null) {
            throw new InvalidSignatureException("Missing Notch Pay signature");
        }
        if (!Hashing.constantTimeEquals(signature.trim().toLowerCase(Locale.ROOT),
                Hashing.hmacSha256Hex(cfg.hashKey().trim(), rawBody))) {
            throw new InvalidSignatureException("Invalid Notch Pay signature");
        }
        JsonNode root;
        try {
            root = mapper.readTree(rawBody);
        } catch (Exception e) {
            throw new InvalidSignatureException("Malformed Notch Pay event");
        }
        String type = text(root, "type");
        if (type == null) {
            throw new InvalidSignatureException("Malformed Notch Pay event");
        }
        JsonNode data = root.path("data");
        String ref = text(data, "reference") != null ? text(data, "reference") : text(data, "id");
        Outcome outcome = switch (type) {
            case "payment.complete", "transfer.complete" -> Outcome.SUCCEEDED;
            case "payment.failed", "payment.canceled", "payment.cancelled", "payment.expired",
                 "transfer.failed", "transfer.canceled", "transfer.cancelled" ->
                    Outcome.FAILED;
            case "payment.partially_pay" -> Outcome.UNKNOWN; // montant incomplet : rapprochement manuel
            default -> Outcome.PENDING; // created, processing, customer.*, beneficiary.* : informatif
        };
        if (outcome == Outcome.PENDING || ref == null) {
            String id = text(root, "id") != null
                    ? text(root, "id") : "evt-" + Hashing.sha256Hex(rawBody).substring(0, 32);
            return new ProviderEvent(id, ref == null ? id : ref, Outcome.PENDING, -1);
        }
        // Contrôle croisé type / statut : toute incohérence part en rapprochement manuel.
        if (status(data) != null && outcome != Outcome.UNKNOWN && outcome(status(data)) != outcome) {
            outcome = Outcome.UNKNOWN;
        }
        return event(type.startsWith("transfer.") ? Kind.PAYOUT : Kind.COLLECTION, ref, outcome, data);
    }

    private ProviderEvent event(Kind kind, String ref, Outcome outcome, JsonNode data) {
        long amount = wholeAmount(text(data, "amount"));
        boolean payout = kind == Kind.PAYOUT;
        String flag = text(data, "sandbox");
        if (!sandbox && ("true".equals(flag) || "1".equals(flag))) {
            outcome = Outcome.UNKNOWN; // opération de test : ne crédite jamais un solde réel
        }
        // Retrait : la commission n'est pas communiquée, elle reste celle fixée à la réservation.
        Long fee = payout || amount < 0 ? null : (Long) percentUp(amount, cfg.collectionFeePercent());
        // Identifiant commun à la notification et à la vérification active : un même résultat n'est appliqué qu'une fois.
        return new ProviderEvent((payout ? "transfer:" : "payment:") + ref + ":" + outcome, ref, outcome, amount, fee,
                null, null, payout ? ADD_ON : "DEDUCTED", outcome == Outcome.FAILED ? reason(data) : null,
                text(data, "merchant_reference") != null ? text(data, "merchant_reference") : text(data, "trxref"));
    }

    /** Motif d'échec : texte de Notch Pay s'il en donne un (numéros masqués), sinon ce que le statut permet de dire. */
    static String reason(JsonNode data) {
        for (String f : new String[]{"failure_reason", "reason"}) {
            String t = text(data, f);
            if (!blank(t)) {
                return forLog(t.trim());
            }
        }
        String s = status(data);
        return "expired".equals(s) ? "délai de confirmation dépassé"
                : "canceled".equals(s) || "cancelled".equals(s) || "abandoned".equals(s) ? "opération annulée" : null;
    }

    // ---------- Vérification active (filet de sécurité des notifications) ----------

    @Override
    public Optional<ProviderEvent> checkStatus(Kind kind, String providerReference) {
        if (!enabled() || providerReference == null || !providerReference.matches(REFERENCE_REGEX)) {
            return Optional.empty();
        }
        boolean payout = kind == Kind.PAYOUT;
        try {
            return fromStatus(kind, providerReference, send(HttpMethod.GET,
                    (payout ? "/transfers/" : "/payments/") + providerReference, payout, null));
        } catch (RateLimitedException e) {
            throw e;
        } catch (ProviderException e) {
            return Optional.empty(); // introuvable, refusé ou injoignable : rien à conclure
        }
    }

    Optional<ProviderEvent> fromStatus(Kind kind, String providerReference, JsonNode root) {
        JsonNode data = node(kind, root);
        boolean same = providerReference.equals(text(data, "reference"))
                || providerReference.equals(text(data, "trxref")) || providerReference.equals(text(data, "id"));
        Outcome outcome = outcome(status(data));
        if (!same || outcome == Outcome.PENDING) {
            return Optional.empty();
        }
        return Optional.of(event(kind, providerReference, outcome, data));
    }

    private static String status(JsonNode data) {
        String s = text(data, "status");
        return s == null ? null : s.trim().toLowerCase(Locale.ROOT);
    }

    static Outcome outcome(String status) {
        return switch (status == null ? "" : status) {
            case "complete" -> Outcome.SUCCEEDED;
            case "failed", "canceled", "cancelled", "expired", "rejected", "abandoned" -> Outcome.FAILED;
            case "incomplete", "refunded", "partialy-refunded", "partially-refunded" -> Outcome.UNKNOWN;
            default -> Outcome.PENDING;
        };
    }

    // ---------- Outils ----------

    /** Référence déjà utilisée (409 pour un paiement, 422 sur « reference » pour un transfert). */
    private static final class DuplicateException extends ProviderException {
        DuplicateException(Throwable cause) {
            super("Notch Pay duplicate reference", true, cause);
        }
    }

    private JsonNode send(HttpMethod method, String path, boolean grant, Map<String, Object> body) {
        String raw;
        try {
            RestClient.RequestBodySpec req = http.method(method).uri(path).accept(MediaType.APPLICATION_JSON);
            if (grant) {
                req.header("X-Grant", cfg.privateKey().trim());
            }
            if (body != null) {
                req.contentType(MediaType.APPLICATION_JSON).body(body);
            }
            raw = req.retrieve().body(String.class);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            String answer = e.getResponseBodyAsString();
            log.warn("Notch Pay {} {} -> HTTP {} {}", method, path, status, forLog(answer));
            if (status == 429) {
                throw new RateLimitedException("Notch Pay rate limit", e);
            }
            if (status == 409 || status == 422 && duplicateReference(answer)) {
                throw new DuplicateException(e);
            }
            boolean refused = e.getStatusCode().is4xxClientError() && status != 408;
            // 401 / 403 : défaut de configuration KIFAA (clé, IP non autorisée) : dans les journaux, pas montré au client.
            throw new ProviderException("Notch Pay HTTP " + status, refused, e,
                    refused && status != 401 && status != 403 ? errorMessage(answer) : null);
        } catch (Exception e) {
            log.warn("Notch Pay {} {} unreachable: {}", method, path, e.toString());
            throw new ProviderException("Notch Pay unreachable", false, e);
        }
        try {
            JsonNode root = mapper.readTree(raw);
            if (root == null || !root.isObject()) {
                throw new IllegalStateException("not an object");
            }
            return root;
        } catch (Exception e) {
            throw new ProviderException("Unexpected Notch Pay response", false, e);
        }
    }

    private boolean duplicateReference(String body) {
        try {
            return mapper.readTree(body).path("errors").has("reference");
        } catch (Exception e) {
            return false;
        }
    }

    private static JsonNode node(Kind kind, JsonNode root) {
        JsonNode n = root.get(kind == Kind.PAYOUT ? "transfer" : "transaction");
        return n != null && n.isObject() ? n : root;
    }

    /** Message lisible d'un refus : première erreur de champ, sinon « message » ; numéros masqués. */
    String errorMessage(String body) {
        try {
            JsonNode n = mapper.readTree(body);
            for (JsonNode field : n.path("errors")) {
                JsonNode first = field.isArray() ? field.path(0) : field;
                if (first.isTextual() && !first.asText().isBlank()) {
                    return forLog(first.asText().trim());
                }
            }
            String m = text(n, "message");
            return blank(m) ? null : forLog(m.trim());
        } catch (Exception e) {
            return null; // corps non JSON
        }
    }

    /** Texte du prestataire pour les journaux et l'écran : tronqué, numéros (téléphone, compte) masqués. */
    static String forLog(String body) {
        if (body == null) {
            return "";
        }
        String s = body.replaceAll("[0-9]{6,}", "######");
        return s.length() > 280 ? s.substring(0, 280) + "..." : s;
    }

    private String channel(String method) {
        String suffix = CHANNEL_SUFFIX.get(method);
        if (suffix == null) {
            throw new IllegalArgumentException("Method not supported by Notch Pay: " + method);
        }
        return cfg.country().toLowerCase(Locale.ROOT) + "." + suffix;
    }

    /** Format attendu : +237XXXXXXXXX. Un numéro camerounais saisi sans indicatif (9 chiffres) est complété. */
    String msisdn(String phone) {
        String d = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        if (d.startsWith("00")) {
            d = d.substring(2);
        }
        return "+" + ("CM".equals(cfg.country()) && d.matches("^6[0-9]{8}$") ? "237" + d : d);
    }

    /** Page de paiement : https uniquement, sinon ignorée (jamais de lien arbitraire montré au client). */
    static String safeCheckoutUrl(String url) {
        if (blank(url)) {
            return null;
        }
        try {
            URI u = URI.create(url.trim());
            return "https".equalsIgnoreCase(u.getScheme()) && u.getHost() != null ? u.toString() : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** -1 si absent ou non entier : le montant incohérent part en rapprochement manuel. */
    static long wholeAmount(String value) {
        try {
            return value == null ? -1 : new BigDecimal(value.trim()).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            return -1;
        }
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        return v == null || v.isNull() || v.isContainerNode() ? null : v.asText();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
