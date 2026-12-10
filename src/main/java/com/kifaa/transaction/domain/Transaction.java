package com.kifaa.transaction.domain;

import com.kifaa.shared.error.BusinessException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "transactions")
public class Transaction {

    public enum Type { PURCHASE, SERVICE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String reference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Type type;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionStatus status;

    @Column(name = "client_user_id", nullable = false, updatable = false)
    private Long clientUserId;

    @Column(name = "supplier_user_id", nullable = false, updatable = false)
    private Long supplierUserId;

    @Column(name = "initiator_user_id", nullable = false, updatable = false)
    private Long initiatorUserId;

    @Column(name = "current_terms_version", nullable = false)
    private int currentTermsVersion;

    @Column(name = "funded_at")
    private Instant fundedAt;

    @Column(name = "shipped_at")
    private Instant shippedAt;

    @Column(name = "received_at")
    private Instant receivedAt;

    @Column(name = "release_eligible_at")
    private Instant releaseEligibleAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(nullable = false, updatable = false)
    private String environment;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Transaction() {
    }

    public Transaction(String reference, Type type, Long clientUserId, Long supplierUserId, Long initiatorUserId,
                       String environment, Instant now) {
        this.reference = reference;
        this.type = type;
        this.clientUserId = clientUserId;
        this.supplierUserId = supplierUserId;
        this.initiatorUserId = initiatorUserId;
        this.environment = environment;
        this.status = TransactionStatus.PENDING_ACCEPTANCE;
        this.currentTermsVersion = 1;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Transition contrôlée par la machine à états ; retourne l'ancien statut. */
    public TransactionStatus moveTo(TransactionStatus next, Instant now) {
        if (!status.canMoveTo(next)) {
            throw BusinessException.conflict("INVALID_TRANSACTION_STATE",
                    "Transition " + status + " -> " + next + " is not allowed");
        }
        TransactionStatus previous = status;
        status = next;
        updatedAt = now;
        switch (next) {
            case FUNDED -> fundedAt = now;
            case SHIPPED -> shippedAt = now;
            case COMPLETED, REFUNDED -> completedAt = now;
            default -> { }
        }
        return previous;
    }

    public void markReceived(Instant now, Instant releaseEligibleAt) {
        moveTo(TransactionStatus.RECEIVED, now);
        this.receivedAt = now;
        this.releaseEligibleAt = releaseEligibleAt;
    }

    public void newTermsVersion(int versionNo, Instant now) {
        this.currentTermsVersion = versionNo;
        this.updatedAt = now;
    }

    public boolean isParty(Long userId) {
        return clientUserId.equals(userId) || supplierUserId.equals(userId);
    }

    public boolean isClient(Long userId) {
        return clientUserId.equals(userId);
    }

    public boolean isSupplier(Long userId) {
        return supplierUserId.equals(userId);
    }

    public Long counterpartyOf(Long userId) {
        return isClient(userId) ? supplierUserId : clientUserId;
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public Type getType() { return type; }
    public TransactionStatus getStatus() { return status; }
    public Long getClientUserId() { return clientUserId; }
    public Long getSupplierUserId() { return supplierUserId; }
    public Long getInitiatorUserId() { return initiatorUserId; }
    public int getCurrentTermsVersion() { return currentTermsVersion; }
    public Instant getFundedAt() { return fundedAt; }
    public Instant getShippedAt() { return shippedAt; }
    public Instant getReceivedAt() { return receivedAt; }
    public Instant getReleaseEligibleAt() { return releaseEligibleAt; }
    public Instant getCompletedAt() { return completedAt; }
    public String getEnvironment() { return environment; }
    public Instant getCreatedAt() { return createdAt; }
}
