package com.kifaa.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "disputes")
public class Dispute {

    public enum Status { OPEN, DECIDED }

    public enum DecisionType { RELEASE_TO_SUPPLIER, FULL_REFUND, PARTIAL_REFUND, OTHER_AGREEMENT }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "opened_by_user_id", nullable = false, updatable = false)
    private Long openedByUserId;

    @Column(nullable = false, updatable = false)
    private String reason;

    @Column(nullable = false)
    private String status;

    @Column(name = "decision_type")
    private String decisionType;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Column(name = "client_refund")
    private Long clientRefund;

    @Column(name = "supplier_amount")
    private Long supplierAmount;

    @Column(name = "platform_amount")
    private Long platformAmount;

    @Column(name = "decided_by_user_id")
    private Long decidedByUserId;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Dispute() {
    }

    public Dispute(Long transactionId, Long openedByUserId, String reason, Instant now) {
        this.transactionId = transactionId;
        this.openedByUserId = openedByUserId;
        this.reason = reason;
        this.status = Status.OPEN.name();
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void decide(DecisionType type, String reason, long clientRefund, long supplierAmount, long platformAmount,
                       Long agentId, Instant now) {
        if (!Status.OPEN.name().equals(status)) {
            throw new IllegalStateException("Dispute already decided");
        }
        this.status = Status.DECIDED.name();
        this.decisionType = type.name();
        this.decisionReason = reason;
        this.clientRefund = clientRefund;
        this.supplierAmount = supplierAmount;
        this.platformAmount = platformAmount;
        this.decidedByUserId = agentId;
        this.decidedAt = now;
        this.updatedAt = now;
    }

    public boolean isOpen() { return Status.OPEN.name().equals(status); }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public Long getOpenedByUserId() { return openedByUserId; }
    public String getReason() { return reason; }
    public String getStatus() { return status; }
    public String getDecisionType() { return decisionType; }
    public String getDecisionReason() { return decisionReason; }
    public Long getClientRefund() { return clientRefund; }
    public Long getSupplierAmount() { return supplierAmount; }
    public Long getPlatformAmount() { return platformAmount; }
    public Long getDecidedByUserId() { return decidedByUserId; }
    public Instant getDecidedAt() { return decidedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
