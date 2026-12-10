package com.kifaa.payment.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * SIMULATION TECHNIQUE — AUCUN ARGENT RÉEL.
 * Permet de tester le parcours complet (paiement, blocage, libération, retrait) sans prestataire.
 * Inutilisable hors environnement SANDBOX ; refusé au démarrage avec le profil prod (AppEnvironment).
 * Les notifications sont signées HMAC-SHA256 exactement comme le serait un webhook réel :
 * le même code de vérification est utilisé.
 */
@Component
public class SandboxPaymentProvider implements PaymentProviderAdapter {

    public static final String CODE = "SANDBOX";
    public static final String SIGNATURE_HEADER = "x-sandbox-signature";

    private final AppEnvironment env;
    private final String secret;
    private final ObjectMapper mapper;

    /** Commission simulée (en %), uniquement pour l'environnement de SIMULATION : 0 par défaut, aucun argent réel. */
    private final java.math.BigDecimal simulatedFeePercent;

    public SandboxPaymentProvider(AppEnvironment env, KifaaProperties props, ObjectMapper mapper,
                                  @org.springframework.beans.factory.annotation.Value("${kifaa.payments.sandbox-fee-percent:0}")
                                  java.math.BigDecimal simulatedFeePercent) {
        this.env = env;
        this.simulatedFeePercent = simulatedFeePercent;
        this.secret = props.payments().sandboxWebhookSecret();
        this.mapper = mapper;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public Set<String> methods() {
        return Set.of("SANDBOX");
    }

    @Override
    public boolean enabled() {
        return env.isSandbox();
    }

    @Override
    public InitResult initiateCollection(CollectionRequest request) {
        requireSandbox();
        return new InitResult("SBX-" + Hashing.alnumCode(12),
                "SIMULATION : aucun argent réel. Utilisez « Simuler la réponse du prestataire ».");
    }

    @Override
    public InitResult initiatePayout(PayoutRequest request) {
        requireSandbox();
        return new InitResult("SBXP-" + Hashing.alnumCode(12), "SIMULATION : aucun virement réel.");
    }

    @Override
    public ProviderEvent verifyAndParse(Map<String, String> headers, String rawBody) {
        requireSandbox();
        String sig = headers.get(SIGNATURE_HEADER);
        if (sig == null || !Hashing.constantTimeEquals(sig, Hashing.hmacSha256Hex(secret, rawBody))) {
            throw new InvalidSignatureException("Invalid sandbox signature");
        }
        try {
            JsonNode n = mapper.readTree(rawBody);
            long amount = n.get("amount").asLong();
            Long fee = n.hasNonNull("fee") ? n.get("fee").asLong() : null;
            return new ProviderEvent(n.get("eventId").asText(), n.get("providerReference").asText(),
                    Outcome.valueOf(n.get("outcome").asText()), amount, fee, fee == null ? null : amount - fee, amount, "DEDUCTED");
        } catch (Exception e) {
            throw new InvalidSignatureException("Malformed sandbox event");
        }
    }

    @Override
    public java.util.OptionalLong estimatePayoutFee(String method, long amount) {
        return java.util.OptionalLong.of(simulatedFee(amount));
    }

    /** Commission simulée, mode DEDUCTED (comme demandé à SasPay). */
    public long simulatedFee(long amount) {
        return java.math.BigDecimal.valueOf(amount).multiply(simulatedFeePercent)
                .divide(java.math.BigDecimal.valueOf(100), 0, java.math.RoundingMode.HALF_UP).longValueExact();
    }

    /** Construit une notification signée (utilisé uniquement par l'écran de simulation). */
    public Map<String, String> signedEvent(String providerReference, Outcome outcome, long amount, String[] bodyOut) {
        requireSandbox();
        String body = "{\"eventId\":\"EVT-" + Hashing.alnumCode(12) + "\",\"providerReference\":\"" + providerReference
                + "\",\"outcome\":\"" + outcome.name() + "\",\"amount\":" + amount + ",\"fee\":" + simulatedFee(amount) + "}";
        bodyOut[0] = body;
        return Map.of(SIGNATURE_HEADER, Hashing.hmacSha256Hex(secret, body));
    }

    private void requireSandbox() {
        if (!env.isSandbox()) {
            throw new IllegalStateException("Sandbox provider used outside SANDBOX environment");
        }
    }
}
