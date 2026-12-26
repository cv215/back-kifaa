package com.kifaa.delivery.arrival;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Demande d'arrivée à usage unique : le fournisseur (ou son livreur) l'ouvre dans MyWakaCM une seule fois. */
@Entity
@Table(name = "delivery_arrival_requests")
public class ArrivalRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Column(name = "token_hash", nullable = false)
    private String tokenHash;

    @Column(name = "created_by", nullable = false)
    private Long createdBy;

    @Column(name = "for_courier", nullable = false)
    private boolean forCourier;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected ArrivalRequest() {
    }

    public ArrivalRequest(Long transactionId, String tokenHash, Long createdBy, boolean forCourier, Instant expiresAt, Instant now) {
        this.transactionId = transactionId;
        this.tokenHash = tokenHash;
        this.createdBy = createdBy;
        this.forCourier = forCourier;
        this.expiresAt = expiresAt;
        this.createdAt = now;
    }

    public boolean usable(Instant now) {
        return usedAt == null && now.isBefore(expiresAt);
    }

    public void markUsed(Instant now) { this.usedAt = now; }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public Long getCreatedBy() { return createdBy; }
    public boolean isForCourier() { return forCourier; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getUsedAt() { return usedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
