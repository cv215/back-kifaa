package com.kifaa.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** Photo de preuve de livraison, chiffrée dans le stockage objet privé. Ajout seul (preuve en cas de litige). */
@Entity
@Immutable
@Table(name = "delivery_proofs")
public class DeliveryProof {

    public enum Kind { SHIPPING_RECEIPT, PARCEL, ARRIVAL, WITH_CLIENT, ON_SITE }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Column(nullable = false)
    private String kind;

    private String note;

    @Column(name = "storage_key", nullable = false)
    private String storageKey;

    @Column(name = "original_filename")
    private String originalFilename;

    @Column(name = "content_type", nullable = false)
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(nullable = false)
    private String sha256;

    @Column(name = "uploaded_by", nullable = false)
    private Long uploadedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected DeliveryProof() {
    }

    public DeliveryProof(Long transactionId, Kind kind, String note, String storageKey, String originalFilename,
                         String contentType, long sizeBytes, String sha256, Long uploadedBy, Instant now) {
        this.transactionId = transactionId;
        this.kind = kind.name();
        this.note = note;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.uploadedBy = uploadedBy;
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public String getKind() { return kind; }
    public String getNote() { return note; }
    public String getStorageKey() { return storageKey; }
    public String getOriginalFilename() { return originalFilename; }
    public String getContentType() { return contentType; }
    public long getSizeBytes() { return sizeBytes; }
    public String getSha256() { return sha256; }
    public Long getUploadedBy() { return uploadedBy; }
    public Instant getCreatedAt() { return createdAt; }
}
