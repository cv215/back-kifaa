package com.kifaa.identityaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "trusted_devices")
public class TrustedDevice {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "device_id", nullable = false, updatable = false)
    private String deviceId;

    private String label;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "last_seen_at", nullable = false)
    private Instant lastSeenAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    protected TrustedDevice() {
    }

    public TrustedDevice(Long userId, String deviceId, String label, Instant now) {
        this.userId = userId;
        this.deviceId = deviceId;
        this.label = label == null ? null : label.substring(0, Math.min(255, label.length()));
        this.createdAt = now;
        this.lastSeenAt = now;
    }

    public boolean isTrusted() { return revokedAt == null; }
    public void seen(Instant now) { this.lastSeenAt = now; }
    public void revoke(Instant now) { this.revokedAt = now; }
    public void restore(Instant now) { this.revokedAt = null; this.lastSeenAt = now; }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getDeviceId() { return deviceId; }
    public String getLabel() { return label; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getLastSeenAt() { return lastSeenAt; }
}
