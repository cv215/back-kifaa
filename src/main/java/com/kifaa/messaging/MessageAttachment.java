package com.kifaa.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** Pièce jointe d'un message (photo, vidéo ou PDF), chiffrée dans le stockage objet privé. */
@Entity
@Immutable
@Table(name = "transaction_message_attachments")
public class MessageAttachment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "message_id", nullable = false)
    private Long messageId;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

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

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected MessageAttachment() {
    }

    public MessageAttachment(Long messageId, Long transactionId, String storageKey, String originalFilename,
                             String contentType, long sizeBytes, String sha256, Instant now) {
        this.messageId = messageId;
        this.transactionId = transactionId;
        this.storageKey = storageKey;
        this.originalFilename = originalFilename;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.createdAt = now;
    }

    public Long getId() { return id; }

    public Long getMessageId() { return messageId; }

    public Long getTransactionId() { return transactionId; }

    public String getStorageKey() { return storageKey; }

    public String getOriginalFilename() { return originalFilename; }

    public String getContentType() { return contentType; }

    public long getSizeBytes() { return sizeBytes; }
}
