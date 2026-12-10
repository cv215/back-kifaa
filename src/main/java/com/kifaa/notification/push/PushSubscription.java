package com.kifaa.notification.push;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Abonnement Web Push d'un navigateur (point de terminaison du service push + clés de chiffrement du navigateur). */
@Entity
@Table(name = "push_subscriptions")
public class PushSubscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String endpoint;

    @Column(name = "endpoint_hash", nullable = false)
    private String endpointHash;

    @Column(nullable = false)
    private String p256dh;

    @Column(name = "auth_secret", nullable = false)
    private String authSecret;

    @Column(name = "user_agent")
    private String userAgent;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "last_success_at")
    private Instant lastSuccessAt;

    protected PushSubscription() {
    }

    public PushSubscription(Long userId, String endpoint, String endpointHash, String p256dh, String authSecret,
                            String userAgent, Instant now) {
        this.userId = userId;
        this.endpoint = endpoint;
        this.endpointHash = endpointHash;
        this.p256dh = p256dh;
        this.authSecret = authSecret;
        this.userAgent = userAgent;
        this.createdAt = now;
    }

    /** Même navigateur, nouvel utilisateur connecté ou clés renouvelées : l'abonnement change de main. */
    public void reassign(Long userId, String p256dh, String authSecret, String userAgent, Instant now) {
        this.userId = userId;
        this.p256dh = p256dh;
        this.authSecret = authSecret;
        this.userAgent = userAgent;
        this.createdAt = now;
    }

    public void succeeded(Instant now) { this.lastSuccessAt = now; }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getEndpoint() { return endpoint; }
    public String getP256dh() { return p256dh; }
    public String getAuthSecret() { return authSecret; }
}
