package com.kifaa.kyc.domain;

import com.kifaa.kyc.domain.IdentityVerification.DocumentType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Métadonnées d'une pièce. Le contenu est chiffré (AES-GCM) dans le stockage objet privé. */
@Entity
@Table(name = "identity_documents")
public class IdentityDocument {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "verification_id", nullable = false, updatable = false)
    private Long verificationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", nullable = false, updatable = false)
    private DocumentType documentType;

    @Column(name = "storage_key", nullable = false, updatable = false)
    private String storageKey;

    @Column(name = "original_filename", updatable = false)
    private String originalFilename;

    @Column(name = "content_type", nullable = false, updatable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Column(nullable = false, updatable = false)
    private String sha256;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Fichier détruit à la fin de la durée de conservation (la ligne reste comme trace). */
    @Column(name = "purged_at")
    private Instant purgedAt;

    protected IdentityDocument() {
    }

    public IdentityDocument(Long verificationId, Long userId, DocumentType documentType, String storageKey,
                            String originalFilename, String contentType, long sizeBytes, String sha256, Instant now) {
        this.verificationId = verificationId;
        this.userId = userId;
        this.documentType = documentType;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public Long getVerificationId() { return verificationId; }
    public Long getUserId() { return userId; }
    public DocumentType getDocumentType() { return documentType; }
    public String getStorageKey() { return storageKey; }
    public String getOriginalFilename() { return originalFilename; }
    public String getContentType() { return contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public String getSha256() { return sha256; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getPurgedAt() { return purgedAt; }
    public void markPurged(Instant now) { this.purgedAt = now; }
}
