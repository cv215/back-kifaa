package com.kifaa.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;

/** Dernier message lu par une partie : sert au compteur de messages non lus. */
@Entity
@IdClass(MessageRead.Key.class)
@Table(name = "transaction_message_reads")
public class MessageRead {

    public record Key(Long userId, Long transactionId) implements Serializable {
        public Key() {
            this(null, null);
        }
    }

    @Id
    @Column(name = "user_id")
    private Long userId;

    @Id
    @Column(name = "transaction_id")
    private Long transactionId;

    @Column(name = "last_read_message_id", nullable = false)
    private Long lastReadMessageId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected MessageRead() {
    }

    public MessageRead(Long userId, Long transactionId, Long lastReadMessageId, Instant now) {
        this.userId = userId;
        this.transactionId = transactionId;
        this.lastReadMessageId = lastReadMessageId;
        this.updatedAt = now;
    }

    /** Le marqueur n'avance jamais en arrière. */
    public void advanceTo(Long messageId, Instant now) {
        if (messageId > lastReadMessageId) {
            this.lastReadMessageId = messageId;
            this.updatedAt = now;
        }
    }

    public Long getLastReadMessageId() { return lastReadMessageId; }
}
