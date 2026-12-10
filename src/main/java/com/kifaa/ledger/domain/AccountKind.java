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
    PROVIDER_CLEARING(NormalSide.DEBIT, false);

    public enum NormalSide { DEBIT, CREDIT }

    private final NormalSide normalSide;
    private final boolean userOwned;

    AccountKind(NormalSide normalSide, boolean userOwned) {
        this.normalSide = normalSide;
        this.userOwned = userOwned;
    }

    public NormalSide normalSide() { return normalSide; }
    public boolean userOwned() { return userOwned; }

    /** Solde signé selon le sens normal du compte. */
    public long balance(long totalDebits, long totalCredits) {
        return normalSide == NormalSide.CREDIT ? totalCredits - totalDebits : totalDebits - totalCredits;
    }
}
