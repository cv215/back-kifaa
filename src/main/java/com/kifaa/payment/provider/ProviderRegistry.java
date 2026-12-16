package com.kifaa.payment.provider;

import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.error.BusinessException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Registre des adaptateurs actifs dans l'instance courante.
 * Chaque adaptateur décide lui-même s'il est utilisable (SANDBOX : environnement SANDBOX uniquement ;
 * Notch Pay : configuré, et clés cohérentes avec l'environnement, contrôlées au démarrage).
 * Un moyen de paiement ne peut être couvert que par un seul adaptateur actif.
 */
@Component
public class ProviderRegistry {

    private final Map<String, PaymentProviderAdapter> byMethod = new HashMap<>();
    private final Map<String, PaymentProviderAdapter> byCode = new HashMap<>();
    private final AppEnvironment env;

    public ProviderRegistry(List<PaymentProviderAdapter> adapters, AppEnvironment env) {
        this.env = env;
        for (PaymentProviderAdapter a : adapters) {
            if (!a.enabled()) {
                continue;
            }
            byCode.put(a.code(), a);
            for (String m : a.methods()) {
                PaymentProviderAdapter previous = byMethod.put(m, a);
                if (previous != null) {
                    throw new IllegalStateException("Payment method " + m + " covered by both "
                            + previous.code() + " and " + a.code());
                }
            }
        }
    }

    public PaymentProviderAdapter forMethod(String method) {
        PaymentProviderAdapter a = byMethod.get(method);
        if (a == null) {
            throw BusinessException.unprocessable("PAYMENT_METHOD_NOT_AVAILABLE",
                    "This payment method is not available yet (no authorised provider integrated)");
        }
        return a;
    }

    public PaymentProviderAdapter forCode(String code) {
        PaymentProviderAdapter a = byCode.get(code);
        if (a == null) {
            throw BusinessException.notFound("PROVIDER_NOT_FOUND", "Unknown provider");
        }
        return a;
    }

    /** Prestataire branché et configuré (Notch Pay désactivé = false). */
    public boolean isActive(String code) {
        return code != null && byCode.containsKey(code);
    }

    public List<String> availableMethods() {
        return byMethod.keySet().stream().sorted().toList();
    }

    public boolean sandbox() {
        return env.isSandbox();
    }
}
