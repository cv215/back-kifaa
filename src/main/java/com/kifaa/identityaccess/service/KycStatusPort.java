package com.kifaa.identityaccess.service;

/**
 * Port exposé par identity-access et implémenté par kyc-kyb :
 * évite une dépendance circulaire entre les deux modules.
 */
public interface KycStatusPort {

    /** Statut du dernier dossier (NONE, DRAFT, PENDING, VERIFIED, REJECTED). */
    String latestStatus(Long userId);

    boolean isVerified(Long userId);

    /** Vérifié avec un dossier fournisseur (selfie avec pièce) ou entreprise. */
    boolean isVerifiedAsSupplier(Long userId);

    /** Raison sociale d'un compte entreprise ; null sinon. */
    String companyName(Long userId);
}
