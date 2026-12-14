package com.kifaa.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

@Entity
@Table(name = "payments")
public class Payment {

    public enum Purpose { DEPOSIT, TRANSACTION_PAYMENT }

    public enum Status { PENDING, CONFIRMED, FAILED, UNKNOWN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String reference;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false)
    private String purpose;

    @Column(name = "transaction_id", updatable = false)
    private Long transactionId;

    @Column(name = "provider_code", nullable = false, updatable = false)
    private String providerCode;

    @Column(nullable = false, updatable = false)
    private String method;

    @Column(name = "provider_reference")
    private String providerReference;

    /** Page de paiement de l'opérateur à ouvrir par le client (https), quand il n'y a pas de demande sur le téléphone. */
    @Column(name = "checkout_url", length = 1000)
    private String checkoutUrl;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, updatable = false)
    private long fee;

    /** Commission SASPAY réellement appliquée (lue dans la notification de l'agrégateur). */
    @Column(name = "provider_cost", nullable = false)
    private long providerCost;

    @Column(nullable = false)
    private String status;

    @Column(name = "failure_reason", length = 300)
    private String failureReason;

    @Column(nullable = false, updatable = false)
    private String environment;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected Payment() {
    }

    public Payment(String reference, String idempotencyKey, Long userId, Purpose purpose, Long transactionId,
                   String providerCode, String method, long amount, long fee, String environment, Instant now) {
        this.reference = reference;
        this.idempotencyKey = idempotencyKey;
        this.userId = userId;
        this.purpose = purpose.name();
        this.transactionId = transactionId;
        this.providerCode = providerCode;
        this.method = method;
        this.amount = amount;
        this.fee = fee;
        this.status = Status.PENDING.name();
        this.environment = environment;
        this.createdAt = now;
        this.updatedAt = now;
    }

    /** Fixe le coût prestataire absorbé par KIFAA (avant le premier enregistrement uniquement). */
    public void recordProviderCost(long cost) {
        absorbProviderCost(cost);
    }

    public void absorbProviderCost(long cost) {
        if (cost < 0) {
            throw new IllegalArgumentException("Negative provider cost");
        }
        this.providerCost = cost;
    }

    /** Montant total attendu du prestataire (montant + frais facturés au client). */
    public long expectedTotal() {
        return amount + fee;
    }

    public void attachProviderReference(String ref, Instant now) {
        attachProviderReference(ref, null, now);
    }

    public void attachProviderReference(String ref, String checkoutUrl, Instant now) {
        this.providerReference = ref;
        this.checkoutUrl = checkoutUrl;
        this.updatedAt = now;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public void setFailureReason(String reason) {
        this.failureReason = reason == null || reason.isBlank() ? null
                : (reason.length() > 300 ? reason.substring(0, 300) : reason);
    }

    /** Lien de paiement, seulement tant que le paiement attend le client. */
    public String getCheckoutUrl() {
        return Status.PENDING.name().equals(status) ? checkoutUrl : null;
    }

    public void setStatus(Status s, Instant now) {
        this.status = s.name();
        this.updatedAt = now;
        if (s == Status.CONFIRMED) {
            this.confirmedAt = now;
        }
    }

    public boolean isPending() {
        return Status.PENDING.name().equals(status) || Status.UNKNOWN.name().equals(status);
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public Long getUserId() { return userId; }
    public String getPurpose() { return purpose; }
    public Long getTransactionId() { return transactionId; }
    public String getProviderCode() { return providerCode; }
    public String getMethod() { return method; }
    public String getProviderReference() { return providerReference; }
    public long getAmount() { return amount; }
    public long getFee() { return fee; }
    public long getProviderCost() { return providerCost; }
    public String getStatus() { return status; }
    public String getEnvironment() { return environment; }
    public Instant getConfirmedAt() { return confirmedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
