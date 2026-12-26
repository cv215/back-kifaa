package com.kifaa.shared.config;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "kifaa")
public record KifaaProperties(Security security, Bootstrap bootstrap, Transaction transaction, Risk risk,
                              Payments payments, Storage storage) {

    public record Security(String jwtSecret, int accessTokenMinutes, int refreshTokenDays, int maxFailedLogins,
                           int lockMinutes, int otpTtlMinutes, int otpMaxAttempts, int rateLimitPerMinute,
                           int authRateLimitPerMinute, List<String> corsAllowedOrigins,
                           int loginMaxAttempts, List<Integer> loginLockStepsMinutes) {
    }

    public record Bootstrap(String superAdminEmail, String superAdminPhone, String superAdminPassword,
                            String superAdminFirstName, String superAdminLastName) {
    }

    public record Transaction(int securityWindowHours, String releaseJobCron) {
    }

    /**
     * @param unverifiedRatePercent taux appliqué tant que les documents de l'utilisateur ne sont pas validés
     *                              (transfert, et sa part de commission sur un achat ou une vente) ; null ou 0 = désactivé.
     *                              Le dépôt reste gratuit.
     */
    public record Risk(boolean requireKycForFinance, java.math.BigDecimal unverifiedRatePercent) {
    }

    public record Payments(boolean sandboxEnabled, String sandboxWebhookSecret, SasPay saspay) {
    }

    /**
     * Agrégateur SasPay (https://docs.saspay.me). L'environnement est déterminé par l'URL appelée,
     * PAS par le préfixe de la clé : la cohérence URL / clé / environnement Kifaa est vérifiée au démarrage.
     */
    public record SasPay(boolean enabled, String baseUrl, String apiKey, String webhookSecret, String country,
                         String currency, int timeoutSeconds) {
    }

    public record Storage(long maxUploadBytes) {
    }
}
