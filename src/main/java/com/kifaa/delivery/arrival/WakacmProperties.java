package com.kifaa.delivery.arrival;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Liaison avec MyWakaCM (preuve d'arrivée au lieu de livraison).
 *
 * @param enabled      fonctionnalité active (exige les trois adresses et le secret)
 * @param frontendUrl  adresse publique de MyWakaCM, où s'ouvre la page « Livraison KIFAA »
 * @param apiUrl       API de MyWakaCM (…/api/v1), appelée pour revérifier une preuve
 * @param sharedSecret secret commun aux deux serveurs (HMAC-SHA256), 32 caractères minimum
 * @param requestHours durée de validité d'une demande d'arrivée
 */
@ConfigurationProperties(prefix = "kifaa.wakacm")
public record WakacmProperties(boolean enabled, String frontendUrl, String apiUrl, String sharedSecret,
                               int requestHours, int timeoutSeconds) {

    public WakacmProperties {
        if (requestHours <= 0) { requestHours = 24; }
        if (timeoutSeconds <= 0) { timeoutSeconds = 15; }
    }

    public boolean ready() {
        return enabled && notBlank(frontendUrl) && notBlank(apiUrl) && sharedSecret != null && sharedSecret.length() >= 32;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
