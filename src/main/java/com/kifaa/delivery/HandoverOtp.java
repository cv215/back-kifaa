package com.kifaa.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Code de remise : distinct du PIN, du mot de passe et de l'ID de transaction (CDC §11). */
@Entity
@Table(name = "handover_otps")
public class HandoverOtp {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "code_hash", nullable = false, updatable = false)
    private String codeHash;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "consumed_at")
    private Instant consumedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected HandoverOtp() {
    }

    public HandoverOtp(Long transactionId, String codeHash, Instant now, Instant expiresAt) {
        this.transactionId = transactionId;
        this.codeHash = codeHash;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public boolean usable(Instant now, int maxAttempts) {
        return consumedAt == null && expiresAt.isAfter(now) && attempts < maxAttempts;
    }

    public void failed() { attempts++; }
    public void consume(Instant now) { consumedAt = now; }
    public void invalidate(Instant now) { if (consumedAt == null) { consumedAt = now; } }

    public Long getId() { return id; }
    public String getCodeHash() { return codeHash; }
}
