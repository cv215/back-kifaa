package com.kifaa.escrow;

import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.domain.JournalDraft;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionTermsVersion;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Module escrow-or-funds-control : SUIVI LOGIQUE des fonds bloqués d'une transaction.
 * Il ne détient aucun fonds : la conservation réelle relève du partenaire financier agréé (D17).
 * Toutes les écritures passent par le grand livre, avec des clés d'idempotence dérivées de la transaction :
 * une même étape ne peut jamais être comptabilisée deux fois.
 */
@Service
public class FundsControlService {

    private final LedgerService ledger;

    public FundsControlService(LedgerService ledger) {
        this.ledger = ledger;
    }

    /** Paiement confirmé par le prestataire : le montant payé par le client devient « bloqué ». */
    @Transactional(propagation = Propagation.MANDATORY)
    public void recordFunding(Transaction tx, TransactionTermsVersion terms, String providerCode, String paymentRef) {
        JournalDraft d = new JournalDraft("TX_FUNDING", "tx-funding:" + tx.getId(),
                "Payment " + paymentRef + " for " + tx.getReference())
                .debit(ledger.providerClearingAccount(providerCode), terms.getClientTotal())
                .credit(ledger.userAccount(tx.getClientUserId(), AccountKind.USER_BLOCKED), terms.getClientTotal());
        ledger.post(d, tx.getId(), tx.getReference(), null);
    }

    /** Libération au fournisseur : net fournisseur + commission plateforme = total bloqué. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void release(Transaction tx, TransactionTermsVersion terms, Long actorId) {
        JournalDraft d = new JournalDraft("TX_RELEASE", "tx-settlement:" + tx.getId(), "Release of " + tx.getReference())
                .debit(ledger.userAccount(tx.getClientUserId(), AccountKind.USER_BLOCKED), terms.getClientTotal())
                .credit(ledger.userAccount(tx.getSupplierUserId(), AccountKind.USER_AVAILABLE), terms.getSupplierNet())
                .credit(ledger.platformCommissionAccount(), terms.getCommissionTotal());
        ledger.post(d, tx.getId(), tx.getReference(), actorId);
    }

    /** Règlement d'un litige selon la répartition décidée et motivée par l'agent (aucune règle automatique). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void settleDispute(Transaction tx, TransactionTermsVersion terms, long clientRefund, long supplierAmount,
                              long platformAmount, Long agentId) {
        if (clientRefund + supplierAmount + platformAmount != terms.getClientTotal()) {
            throw new IllegalArgumentException("Split must equal the blocked amount");
        }
        JournalDraft d = new JournalDraft("TX_DISPUTE_SETTLEMENT", "tx-settlement:" + tx.getId(),
                "Dispute settlement of " + tx.getReference())
                .debit(ledger.userAccount(tx.getClientUserId(), AccountKind.USER_BLOCKED), terms.getClientTotal())
                .credit(ledger.userAccount(tx.getClientUserId(), AccountKind.USER_AVAILABLE), clientRefund)
                .credit(ledger.userAccount(tx.getSupplierUserId(), AccountKind.USER_AVAILABLE), supplierAmount)
                .credit(ledger.platformCommissionAccount(), platformAmount);
        ledger.post(d, tx.getId(), tx.getReference(), agentId);
    }
}
