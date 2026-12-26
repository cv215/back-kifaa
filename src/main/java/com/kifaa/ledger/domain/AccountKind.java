package com.kifaa.ledger.domain;

/**
 * Types de comptes du grand livre.
 * Les comptes utilisateurs sont des passifs (normal = CREDIT) : la plateforme / le partenaire doit ces sommes.
 * PROVIDER_CLEARING est un actif (normal = DEBIT) : sommes détenues chez le prestataire / partenaire agréé.
 */
public enum AccountKind {
    USER_AVAILABLE(NormalSide.CREDIT, true),
    USER_BLOCKED(NormalSide.CREDIT, true),
    USER_PENDING_PAYOUT(NormalSide.CREDIT, true),
    USER_REFERRAL(NormalSide.CREDIT, true),
    PLATFORM_COMMISSION(NormalSide.CREDIT, false),
    /** Charge : frais des prestataires de paiement pris en charge par KIFAA (dépôts nets). */
    PLATFORM_PROVIDER_FEES(NormalSide.DEBIT, false),
    /** Frais de transfert hors commission KIFAA (p × MT - CP) : affectation à valider par le Super Admin. */
    PLATFORM_TRANSFER_FEES(NormalSide.CREDIT, false),
    PROVIDER_CLEARING(NormalSide.DEBIT, false),
    /**
     * Ajustements manuels du Super Admin (crédit ou débit d'un compte client) : contrepartie comptable qui garde le grand
     * livre équilibré. Solde positif = argent injecté par KIFAA ; il peut devenir négatif (retrait net par KIFAA).
     */
    PLATFORM_ADJUSTMENTS(NormalSide.DEBIT, false, true);

    public enum NormalSide { DEBIT, CREDIT }

    private final NormalSide normalSide;
    private final boolean userOwned;
    private final boolean mayBeNegative;

    AccountKind(NormalSide normalSide, boolean userOwned) {
        this(normalSide, userOwned, false);
    }

    AccountKind(NormalSide normalSide, boolean userOwned, boolean mayBeNegative) {
        this.normalSide = normalSide;
        this.userOwned = userOwned;
        this.mayBeNegative = mayBeNegative;
    }

    public NormalSide normalSide() { return normalSide; }
    public boolean userOwned() { return userOwned; }
    /** Compte de contrepartie dont le solde peut être négatif (jamais un compte client). */
    public boolean mayBeNegative() { return mayBeNegative; }

    /** Solde signé selon le sens normal du compte. */
    public long balance(long totalDebits, long totalCredits) {
        return normalSide == NormalSide.CREDIT ? totalCredits - totalDebits : totalDebits - totalCredits;
    }
}
