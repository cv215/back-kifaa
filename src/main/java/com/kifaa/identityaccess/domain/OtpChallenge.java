package com.kifaa.identityaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "otp_challenges")
public class OtpChallenge {

    public enum Purpose { EMAIL_VERIFICATION, PHONE_VERIFICATION, NEW_DEVICE, PAYOUT_DESTINATION, PASSWORD_RESET, PAYOUT_CONFIRMATION, ACCOUNT_DELETION }

    public enum Channel { EMAIL, SMS }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Purpose purpose;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Channel channel;

    @Column(updatable = false)
    private String context;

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

    protected OtpChallenge() {
    }

    public OtpChallenge(Long userId, Purpose purpose, Channel channel, String context, String codeHash,
                        Instant now, Instant expiresAt) {
        this.userId = userId;
        this.purpose = purpose;
        this.channel = channel;
        this.context = context;
        this.codeHash = codeHash;
        this.createdAt = now;
        this.expiresAt = expiresAt;
    }

    public boolean usable(Instant now, int maxAttempts) {
        return consumedAt == null && expiresAt.isAfter(now) && attempts < maxAttempts;
    }

    public void failedAttempt() { attempts++; }
    public void consume(Instant now) { consumedAt = now; }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public Purpose getPurpose() { return purpose; }
    public Channel getChannel() { return channel; }
    public String getContext() { return context; }
    public String getCodeHash() { return codeHash; }
}
