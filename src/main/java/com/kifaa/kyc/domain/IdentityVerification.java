package com.kifaa.kyc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

@Entity
@Table(name = "identity_verifications")
public class IdentityVerification {

    public enum ProfileType { CLIENT, SUPPLIER, BUSINESS }

    public enum Status { DRAFT, PENDING, VERIFIED, REJECTED }

    public enum DocumentType {
        FACE_PHOTO, ID_DOCUMENT, SELFIE_WITH_ID,
        RCCM, TAX_CERTIFICATE, PREMISES_PHOTO, LEGAL_REP_ID, REPRESENTATION_PROOF, BENEFICIAL_OWNERS
    }

    /** Pièces requises par profil, conformément au CDC §5. BENEFICIAL_OWNERS : « lorsque nécessaire ». */
    public static Set<DocumentType> requiredDocuments(ProfileType type) {
        return switch (type) {
            case CLIENT -> EnumSet.of(DocumentType.FACE_PHOTO, DocumentType.ID_DOCUMENT);
            case SUPPLIER -> EnumSet.of(DocumentType.FACE_PHOTO, DocumentType.ID_DOCUMENT, DocumentType.SELFIE_WITH_ID);
            case BUSINESS -> EnumSet.of(DocumentType.RCCM, DocumentType.TAX_CERTIFICATE, DocumentType.PREMISES_PHOTO,
                    DocumentType.LEGAL_REP_ID, DocumentType.REPRESENTATION_PROOF);
        };
    }

    public static Set<DocumentType> allowedDocuments(ProfileType type) {
        Set<DocumentType> s = EnumSet.copyOf(requiredDocuments(type));
        if (type == ProfileType.BUSINESS) {
            s.add(DocumentType.BENEFICIAL_OWNERS);
        }
        return s;
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "profile_type", nullable = false, updatable = false)
    private ProfileType profileType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "reviewer_user_id")
    private Long reviewerUserId;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected IdentityVerification() {
    }

    public IdentityVerification(Long userId, ProfileType profileType, Instant now) {
        this.userId = userId;
        this.profileType = profileType;
        this.status = Status.DRAFT;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void submit(Instant now) {
        if (status != Status.DRAFT) {
            throw new IllegalStateException("Only a draft can be submitted");
        }
        status = Status.PENDING;
        submittedAt = now;
        updatedAt = now;
    }

    public void approve(Long reviewerId, Instant now) {
        review(reviewerId, now);
        status = Status.VERIFIED;
        rejectionReason = null;
    }

    public void reject(Long reviewerId, String reason, Instant now) {
        review(reviewerId, now);
        status = Status.REJECTED;
        rejectionReason = reason;
    }

    private void review(Long reviewerId, Instant now) {
        if (status != Status.PENDING) {
            throw new IllegalStateException("Only a pending file can be reviewed");
        }
        reviewerUserId = reviewerId;
        reviewedAt = now;
        updatedAt = now;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public ProfileType getProfileType() { return profileType; }
    public Status getStatus() { return status; }
    public String getRejectionReason() { return rejectionReason; }
    public Long getReviewerUserId() { return reviewerUserId; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Instant getReviewedAt() { return reviewedAt; }
    public Instant getCreatedAt() { return createdAt; }
}
