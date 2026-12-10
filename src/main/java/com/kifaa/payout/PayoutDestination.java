package com.kifaa.payout;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Coordonnée de retrait. Le numéro est chiffré (AES-GCM) ; seule une version masquée est affichée. */
@Entity
@Table(name = "payout_destinations")
public class PayoutDestination {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false)
    private String method;

    @Column(name = "holder_name", nullable = false, updatable = false)
    private String holderName;

    @Column(name = "account_encrypted", nullable = false, updatable = false)
    private String accountEncrypted;

    @Column(name = "account_masked", nullable = false, updatable = false)
    private String accountMasked;

    @Column(nullable = false)
    private boolean verified;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Column(name = "disabled_at")
    private Instant disabledAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PayoutDestination() {
    }

    public PayoutDestination(Long userId, String method, String holderName, String accountEncrypted, String accountMasked,
                             Instant now) {
        this.userId = userId;
        this.method = method;
        this.holderName = holderName;
        this.accountEncrypted = accountEncrypted;
        this.accountMasked = accountMasked;
        this.createdAt = now;
    }

    public boolean usable() {
        return verified && disabledAt == null;
    }

    public void markVerified(Instant now) {
        this.verified = true;
        this.verifiedAt = now;
    }

    public void setPrimary(boolean p) { this.primary = p; }
    public void disable(Instant now) { this.disabledAt = now; this.primary = false; }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getMethod() { return method; }
    public String getHolderName() { return holderName; }
    public String getAccountEncrypted() { return accountEncrypted; }
    public String getAccountMasked() { return accountMasked; }
    public boolean isVerified() { return verified; }
    public boolean isPrimary() { return primary; }
    public Instant getDisabledAt() { return disabledAt; }
    public Instant getCreatedAt() { return createdAt; }
}
