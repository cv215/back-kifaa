package com.kifaa.transaction.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Cycle de vie d'une transaction sécurisée (CDC §9). Machine à états pure.
 */
public enum TransactionStatus {
    PENDING_ACCEPTANCE,   // conditions proposées, en attente de l'autre partie
    REFUSED,
    AWAITING_PAYMENT,     // les deux parties ont accepté la même version des conditions
    FUNDED,               // paiement confirmé serveur-à-serveur par le prestataire
    SHIPPED,              // expédition / remise confirmée par le fournisseur
    RECEIVED,             // réception confirmée par le client : début du délai de sécurité
    DISPUTED,             // litige ouvert : libération automatique suspendue
    COMPLETED,            // fonds libérés au fournisseur
    REFUNDED,             // remboursement total ou partiel décidé
    CANCELLED;

    public Set<TransactionStatus> allowedNext() {
        return switch (this) {
            case PENDING_ACCEPTANCE -> EnumSet.of(PENDING_ACCEPTANCE, AWAITING_PAYMENT, REFUSED, CANCELLED);
            case AWAITING_PAYMENT -> EnumSet.of(PENDING_ACCEPTANCE, FUNDED, CANCELLED);
            case FUNDED -> EnumSet.of(SHIPPED, DISPUTED);
            case SHIPPED -> EnumSet.of(RECEIVED, DISPUTED);
            case RECEIVED -> EnumSet.of(COMPLETED, DISPUTED);
            case DISPUTED -> EnumSet.of(COMPLETED, REFUNDED);
            case REFUSED, COMPLETED, REFUNDED, CANCELLED -> EnumSet.noneOf(TransactionStatus.class);
        };
    }

    public boolean canMoveTo(TransactionStatus next) {
        return allowedNext().contains(next);
    }

    /** Les conditions ne sont modifiables qu'avant le paiement (aucune modification silencieuse ensuite). */
    public boolean termsEditable() {
        return this == PENDING_ACCEPTANCE || this == AWAITING_PAYMENT;
    }

    /** Statuts dans lesquels un litige peut être ouvert. */
    public boolean disputeAllowed() {
        return this == FUNDED || this == SHIPPED || this == RECEIVED;
    }
}
