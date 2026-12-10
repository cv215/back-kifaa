package com.kifaa.identityaccess.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Entity
@Table(name = "users")
public class User {

    public enum AccountType { INDIVIDUAL, BUSINESS, STAFF }

    public enum Mode { CLIENT, SUPPLIER }

    /** PENDING_DELETION : suppression demandée, restaurable 30 jours ; CLOSED : clôturé (données anonymisées). */
    public enum Status { ACTIVE, SUSPENDED, CLOSED, PENDING_DELETION }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_code", nullable = false, updatable = false)
    private String userCode;

    @Column(name = "referral_code", nullable = false, updatable = false)
    private String referralCode;

    @Column(nullable = false)
    private String email;

    @Column(nullable = false)
    private String phone;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "pin_hash")
    private String pinHash;

    @Column(name = "pin_failed_attempts", nullable = false)
    private int pinFailedAttempts;

    @Column(name = "pin_locked_until")
    private Instant pinLockedUntil;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, updatable = false)
    private AccountType accountType;

    @Enumerated(EnumType.STRING)
    @Column(name = "active_mode")
    private Mode activeMode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    /** Mise à jour par PresenceService (requête directe) : jamais écrite par JPA. */
    @Column(name = "last_seen_at", insertable = false, updatable = false)
    private Instant lastSeenAt;

    @Column(name = "deletion_requested_at")
    private Instant deletionRequestedAt;

    @Column(name = "deletion_scheduled_at")
    private Instant deletionScheduledAt;

    /** Version des CGU / politique de confidentialité acceptée à l'inscription, et date (preuve du consentement). */
    @Column(name = "terms_version")
    private String termsVersion;

    @Column(name = "terms_accepted_at")
    private Instant termsAcceptedAt;

    /** Clôture du compte : point de départ de la conservation des pièces d'identité. */
    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "email_verified", nullable = false)
    private boolean emailVerified;

    @Column(name = "phone_verified", nullable = false)
    private boolean phoneVerified;

    @Column(name = "failed_login_attempts", nullable = false)
    private int failedLoginAttempts;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    /** Nombre de blocages temporaires de connexion consécutifs (remis à zéro par une connexion réussie). */
    @Column(name = "login_lockouts", nullable = false)
    private int loginLockouts;

    /** Compte bloqué après le dernier palier : seul le service client peut le débloquer. */
    @Column(name = "login_blocked_at")
    private Instant loginBlockedAt;

    @Column(name = "must_change_password", nullable = false)
    private boolean mustChangePassword;

    @Column(name = "referred_by_user_id")
    private Long referredByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    @ManyToMany(fetch = FetchType.EAGER)
    @JoinTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"),
            inverseJoinColumns = @JoinColumn(name = "role_id"))
    private Set<Role> roles = new HashSet<>();

    protected User() {
    }

    public User(String userCode, String referralCode, String email, String phone, String passwordHash,
                AccountType accountType, Instant now) {
        this.userCode = userCode;
        this.referralCode = referralCode;
        this.email = email;
        this.phone = phone;
        this.passwordHash = passwordHash;
        this.accountType = accountType;
        this.activeMode = accountType == AccountType.INDIVIDUAL ? Mode.CLIENT : null;
        this.status = Status.ACTIVE;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public boolean isLocked(Instant now) {
        return lockedUntil != null && lockedUntil.isAfter(now);
    }

    /** Issue d'un échec de connexion. */
    public enum LoginLock { NONE, TEMPORARY, BLOCKED }

    /**
     * Échec de connexion. Au bout de maxAttempts échecs : blocage temporaire selon le palier courant
     * (stepsMinutes, ex. [10, 20]) ; une fois les paliers épuisés, blocage jusqu'au service client.
     * Si canBeBlocked est faux (super administrateur), le dernier palier temporaire se répète.
     */
    public LoginLock registerFailedLogin(int maxAttempts, List<Integer> stepsMinutes, boolean canBeBlocked, Instant now) {
        failedLoginAttempts++;
        LoginLock result = LoginLock.NONE;
        if (failedLoginAttempts >= maxAttempts) {
            failedLoginAttempts = 0;
            if (loginLockouts < stepsMinutes.size() || !canBeBlocked) {
                int step = Math.min(loginLockouts, stepsMinutes.size() - 1);
                lockedUntil = now.plusSeconds(stepsMinutes.get(step) * 60L);
                loginLockouts++;
                result = LoginLock.TEMPORARY;
            } else {
                loginBlockedAt = now;
                lockedUntil = null;
                result = LoginLock.BLOCKED;
            }
        }
        touch(now);
        return result;
    }

    public boolean isLoginBlocked() { return loginBlockedAt != null; }

    /** Déblocage par le service client : compteurs remis à zéro. */
    public void unblockLogin(Instant now) {
        loginBlockedAt = null;
        lockedUntil = null;
        failedLoginAttempts = 0;
        loginLockouts = 0;
        touch(now);
    }

    public void registerSuccessfulLogin(Instant now) {
        failedLoginAttempts = 0;
        lockedUntil = null;
        loginLockouts = 0;
        touch(now);
    }

    /** Après une réinitialisation du mot de passe (identité prouvée par code) : le verrouillage anti-force brute est levé. */
    public void clearLoginLock(Instant now) {
        failedLoginAttempts = 0;
        lockedUntil = null;
        loginLockouts = 0;
        touch(now);
    }

    public boolean isPinLocked(Instant now) {
        return pinLockedUntil != null && pinLockedUntil.isAfter(now);
    }

    public void registerPinFailure(int max, int lockMinutes, Instant now) {
        pinFailedAttempts++;
        if (pinFailedAttempts >= max) {
            pinLockedUntil = now.plusSeconds(lockMinutes * 60L);
            pinFailedAttempts = 0;
        }
        touch(now);
    }

    public void registerPinSuccess() {
        pinFailedAttempts = 0;
        pinLockedUntil = null;
    }

    public void touch(Instant now) {
        this.updatedAt = now;
    }

    public void changePassword(String newHash, Instant now) {
        this.passwordHash = newHash;
        this.mustChangePassword = false;
        touch(now);
    }

    public void switchMode(Mode mode, Instant now) {
        if (accountType != AccountType.INDIVIDUAL) {
            throw new IllegalStateException("Only individual accounts have client/supplier modes");
        }
        this.activeMode = mode;
        touch(now);
    }

    public Long getId() { return id; }
    public String getUserCode() { return userCode; }
    public String getReferralCode() { return referralCode; }
    public String getEmail() { return email; }
    public String getPhone() { return phone; }
    public String getPasswordHash() { return passwordHash; }
    public String getPinHash() { return pinHash; }
    public void setPinHash(String pinHash) { this.pinHash = pinHash; }
    public AccountType getAccountType() { return accountType; }
    public Mode getActiveMode() { return activeMode; }
    public Status getStatus() { return status; }
    public Instant getDeletionScheduledAt() { return deletionScheduledAt; }

    /** Suppression demandée : plus aucun accès, restauration possible jusqu'à l'échéance. */
    public void requestDeletion(Instant now, Instant scheduledAt) {
        this.status = Status.PENDING_DELETION;
        this.deletionRequestedAt = now;
        this.deletionScheduledAt = scheduledAt;
        touch(now);
    }

    public void cancelDeletion(Instant now) {
        this.status = Status.ACTIVE;
        this.deletionRequestedAt = null;
        this.deletionScheduledAt = null;
        touch(now);
    }

    /** Fin du délai : coordonnées remplacées (uniques, jamais joignables), aucun secret de connexion utilisable. */
    public void anonymize(String unusablePasswordHash, Instant now) {
        this.email = "deleted-" + id + "@deleted.invalid";
        this.phone = "DELETED-" + id;
        this.passwordHash = unusablePasswordHash;
        this.pinHash = null;
        this.emailVerified = false;
        this.phoneVerified = false;
        this.status = Status.CLOSED;
        this.closedAt = now;
        touch(now);
    }
    public void setStatus(Status status) {
        if (status == Status.CLOSED && this.closedAt == null) {
            this.closedAt = Instant.now();
        }
        this.status = status;
    }
    public void acceptTerms(String version, Instant now) {
        this.termsVersion = version;
        this.termsAcceptedAt = now;
    }
    public String getTermsVersion() { return termsVersion; }
    public Instant getTermsAcceptedAt() { return termsAcceptedAt; }
    public Instant getClosedAt() { return closedAt; }
    public boolean isEmailVerified() { return emailVerified; }
    public void setEmailVerified(boolean v) { this.emailVerified = v; }
    public boolean isPhoneVerified() { return phoneVerified; }
    public void setPhoneVerified(boolean v) { this.phoneVerified = v; }
    public Instant getLockedUntil() { return lockedUntil; }
    public int getLoginLockouts() { return loginLockouts; }
    public Instant getLoginBlockedAt() { return loginBlockedAt; }
    public boolean isMustChangePassword() { return mustChangePassword; }
    public void setMustChangePassword(boolean v) { this.mustChangePassword = v; }
    public Long getReferredByUserId() { return referredByUserId; }
    public void setReferredByUserId(Long id) { this.referredByUserId = id; }
    public Instant getCreatedAt() { return createdAt; }
    public Set<Role> getRoles() { return roles; }
    public Instant getLastSeenAt() { return lastSeenAt; }
}
