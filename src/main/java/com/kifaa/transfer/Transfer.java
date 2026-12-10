package com.kifaa.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** Transfert exécuté : immuable, non annulable unilatéralement (CDC §12). */
@Entity
@Immutable
@Table(name = "transfers")
public class Transfer {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String reference;

    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;

    @Column(name = "sender_user_id", nullable = false)
    private Long senderUserId;

    @Column(name = "recipient_user_id", nullable = false)
    private Long recipientUserId;

    @Column(nullable = false)
    private long amount;

    @Column(name = "sender_fee", nullable = false)
    private long senderFee;

    @Column(name = "recipient_fee", nullable = false)
    private long recipientFee;

    /** Ancienne règle de commission (transferts antérieurs au moteur financier uniquement). */
    @Column(name = "commission_rule_id", updatable = false)
    private Long commissionRuleId;

    /** CP = 1,5/100 × MT. */
    @Column(name = "kifaa_commission", updatable = false)
    private Long kifaaCommission;

    @Column(name = "rule_version_id", updatable = false)
    private Long ruleVersionId;

    @Column(nullable = false)
    private String status;

    @Column(nullable = false)
    private String environment;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Transfer() {
    }

    public Transfer(String reference, String idempotencyKey, Long senderUserId, Long recipientUserId, long amount,
                    long senderFee, long kifaaCommission, Long ruleVersionId, String environment, Instant now) {
        this.reference = reference;
        this.idempotencyKey = idempotencyKey;
        this.senderUserId = senderUserId;
        this.recipientUserId = recipientUserId;
        this.amount = amount;
        this.senderFee = senderFee;
        this.recipientFee = 0;
        this.kifaaCommission = kifaaCommission;
        this.ruleVersionId = ruleVersionId;
        this.status = "EXECUTED";
        this.environment = environment;
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public Long getSenderUserId() { return senderUserId; }
    public Long getRecipientUserId() { return recipientUserId; }
    public long getAmount() { return amount; }
    public long getSenderFee() { return senderFee; }
    public long getRecipientFee() { return recipientFee; }
    public Long getKifaaCommission() { return kifaaCommission; }
    public Long getRuleVersionId() { return ruleVersionId; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
}
