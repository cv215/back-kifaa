package com.kifaa.legal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Identité légale de l'éditeur, publiée dans les mentions légales, les CGU et la politique de confidentialité
 * (loi n° 2010/021 du 21 décembre 2010 sur le commerce électronique, art. 30). Rien n'est deviné : chaque valeur
 * vient de l'environnement (KIFAA_LEGAL_*). Une valeur absente est signalée au démarrage et affichée « à compléter ».
 *
 * @param kycRetentionYears durée de conservation des pièces d'identité après la clôture du compte (années)
 */
@ConfigurationProperties(prefix = "kifaa.legal")
public record LegalProperties(String companyName, String legalForm, String shareCapital, String headOffice,
                              String rccm, String taxId, String email, String phone, String publicationDirector,
                              String dataProtectionEmail, String hostingProvider, String hostingAddress,
                              String authorization, Integer kycRetentionYears, Integer backupRetentionDays) {

    /** Version des CGU et de la politique de confidentialité : à changer à chaque modification du texte. */
    public static final String TERMS_VERSION = "2026-12-10";

    public int kycYears() {
        return kycRetentionYears == null || kycRetentionYears < 1 ? 10 : kycRetentionYears;
    }
}
