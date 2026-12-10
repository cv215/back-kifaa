package com.kifaa.identityaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Profil (module user-profile). Stocké à côté du compte, relation 1-1 par user_id. */
@Entity
@Table(name = "user_profiles")
public class UserProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "first_name", nullable = false)
    private String firstName;

    @Column(name = "last_name", nullable = false)
    private String lastName;

    @Column(nullable = false)
    private String country;

    @Column(nullable = false)
    private String city;

    @Column(name = "preferred_language", nullable = false)
    private String preferredLanguage;

    @Column(name = "photo_document_id")
    private Long photoDocumentId;

    @Column(name = "avatar_key")
    private String avatarKey;

    @Column(name = "avatar_content_type")
    private String avatarContentType;

    @Column(name = "avatar_updated_at")
    private Instant avatarUpdatedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected UserProfile() {
    }

    public UserProfile(Long userId, String firstName, String lastName, String country, String city,
                       String preferredLanguage, Instant now) {
        this.userId = userId;
        this.firstName = firstName;
        this.lastName = lastName;
        this.country = country;
        this.city = city;
        this.preferredLanguage = preferredLanguage;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void update(String city, String preferredLanguage, Instant now) {
        this.city = city;
        this.preferredLanguage = preferredLanguage;
        this.updatedAt = now;
    }

    public void setPhotoDocumentId(Long id, Instant now) {
        this.photoDocumentId = id;
        this.updatedAt = now;
    }

    /** Remplace la photo de profil ; renvoie la clé de l'ancienne (à supprimer du stockage) ou null. */
    public String setAvatar(String key, String contentType, Instant now) {
        String previous = this.avatarKey;
        this.avatarKey = key;
        this.avatarContentType = contentType;
        this.avatarUpdatedAt = now;
        this.updatedAt = now;
        return previous;
    }

    /** Anonymisation à la clôture : renvoie la clé de la photo de profil à supprimer du stockage (ou null). */
    public String anonymize(Instant now) {
        this.firstName = "Compte";
        this.lastName = "supprimé";
        this.city = "-";
        this.photoDocumentId = null;
        return clearAvatar(now);
    }

    public String clearAvatar(Instant now) {
        return setAvatar(null, null, now);
    }

    /** Une photo est visible : photo de profil choisie, sinon photo du visage déposée pour la vérification. */
    public boolean hasPhoto() {
        return avatarKey != null || photoDocumentId != null;
    }

    /** Valeur qui change à chaque nouvelle photo (sert au cache du navigateur), null sans photo. */
    public Long photoVersion() {
        if (avatarKey != null) {
            return avatarUpdatedAt.toEpochMilli();
        }
        return photoDocumentId == null ? null : photoDocumentId;
    }

    public String getAvatarKey() { return avatarKey; }

    public String getAvatarContentType() { return avatarContentType; }

    public String displayName() {
        return firstName + " " + lastName;
    }

    /** Nom minimal affiché à un tiers (prénom + initiale) : règle de confidentialité CDC §6/§12. */
    public String maskedName() {
        return firstName + " " + (lastName.isEmpty() ? "" : lastName.charAt(0) + ".");
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getFirstName() { return firstName; }
    public String getLastName() { return lastName; }
    public String getCountry() { return country; }
    public String getCity() { return city; }
    public String getPreferredLanguage() { return preferredLanguage; }
    public Long getPhotoDocumentId() { return photoDocumentId; }
}
