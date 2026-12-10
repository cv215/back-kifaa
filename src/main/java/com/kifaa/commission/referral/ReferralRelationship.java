package com.kifaa.commission.referral;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * Lien de parrainage direct (niveau 1). Les niveaux supérieurs se déduisent en remontant la chaîne.
 * Aucune récompense n'est calculée tant que D8 (niveaux, taux, plafonds) n'est pas validé.
 */
@Entity
@Table(name = "referral_relationships")
public class ReferralRelationship {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "referrer_user_id", nullable = false, updatable = false)
    private Long referrerUserId;

    @Column(name = "referred_user_id", nullable = false, updatable = false)
    private Long referredUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ReferralRelationship() {
    }

    public ReferralRelationship(Long referrerUserId, Long referredUserId, Instant now) {
        this.referrerUserId = referrerUserId;
        this.referredUserId = referredUserId;
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public Long getReferrerUserId() { return referrerUserId; }
    public Long getReferredUserId() { return referredUserId; }
    public Instant getCreatedAt() { return createdAt; }
}
