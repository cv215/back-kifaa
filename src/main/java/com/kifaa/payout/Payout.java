package com.kifaa.payout;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "payouts")
public class Payout {

    public enum Status { RESERVED, SENT, CONFIRMED, FAILED, UNKNOWN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String reference;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "destination_id", nullable = false, updatable = false)
    private Long destinationId;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, updatable = false)
    private long fee;

    @Column(nullable = false)
    private String status;

    @jakarta.persistence.Column(name = "failure_reason", length = 300)
    private String failureReason;

    public String getFailureReason() {
        return failureReason;
    }

    public void setFailureReason(String reason) {
        this.failureReason = reason == null || reason.isBlank() ? null
                : (reason.length() > 300 ? reason.substring(0, 300) : reason);
    }

    @Column(name = "provider_reference")
    private String providerReference;

    @Column(nullable = false, updatable = false)
    private String environment;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** MR : montant réellement retirable (MP - commission SasPay estimée avant envoi). */
    /** Montant envoyé au prestataire (MP - commission KIFAA) ; null pour les retraits antérieurs (envoi de MP). */
    @Column(name = "sent_amount")
    private Long sentAmount;

    @Column(name = "real_amount")
    private Long realAmount;

    /** Montant retiré du solde disponible SD (MR + 1/100 × SD, ou SD entier au scénario C). */
    @Column(name = "debited_amount")
    private Long debitedAmount;

    /** CP générée par ce retrait. */
    @Column(name = "kifaa_commission")
    private Long kifaaCommission;

    /** Commission SasPay réellement appliquée (notification de l'agrégateur). */
    @Column(name = "actual_provider_fee")
    private Long actualProviderFee;

    @Column(name = "rule_version_id")
    private Long ruleVersionId;

    @Version
    private long version;

    protected Payout() {
    }

    public Payout(String reference, String idempotencyKey, Long userId, Long destinationId, long amount, long fee,
                  String environment, Instant now) {
        this.reference = reference;
        this.idempotencyKey = idempotencyKey;
        this.userId = userId;
        this.destinationId = destinationId;
        this.amount = amount;
        this.fee = fee;
        this.status = Status.RESERVED.name();
        this.environment = environment;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void sent(String providerRef, Instant now) {
        this.providerReference = providerRef;
        this.status = Status.SENT.name();
        this.updatedAt = now;
    }

    public void setStatus(Status s, Instant now) {
        this.status = s.name();
        this.updatedAt = now;
    }

    /** Montants du moteur financier, fixés à la réservation (fee = commission SasPay estimée). */
    public void applyEngine(long sentAmount, long realAmount, long debitedAmount, long kifaaCommission, Long ruleVersionId) {
        this.sentAmount = sentAmount;
        this.realAmount = realAmount;
        this.debitedAmount = debitedAmount;
        this.kifaaCommission = kifaaCommission;
        this.ruleVersionId = ruleVersionId;
    }

    public void recordActualProviderFee(Long fee) {
        this.actualProviderFee = fee;
    }

    public boolean awaitingProvider() {
        return Status.SENT.name().equals(status) || Status.UNKNOWN.name().equals(status);
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public Long getUserId() { return userId; }
    public Long getDestinationId() { return destinationId; }
    public long getAmount() { return amount; }
    public long getFee() { return fee; }
    public Long getRealAmount() { return realAmount; }
    /** Montant envoyé au prestataire (MP pour un retrait antérieur à la commission sur retrait). */
    public long sentToProvider() { return sentAmount != null ? sentAmount : amount; }
    public Long getDebitedAmount() { return debitedAmount; }
    public Long getKifaaCommission() { return kifaaCommission; }
    public Long getActualProviderFee() { return actualProviderFee; }
    public Long getRuleVersionId() { return ruleVersionId; }
    public String getStatus() { return status; }
    public String getProviderReference() { return providerReference; }
    public Instant getCreatedAt() { return createdAt; }
}
