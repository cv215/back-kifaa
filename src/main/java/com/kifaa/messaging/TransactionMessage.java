package com.kifaa.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** Message échangé entre les deux parties d'une transaction. Ajout seul : c'est une preuve en cas de litige. */
@Entity
@Immutable
@Table(name = "transaction_messages")
public class TransactionMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Column(name = "sender_user_id", nullable = false)
    private Long senderUserId;

    private String body;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TransactionMessage() {
    }

    public TransactionMessage(Long transactionId, Long senderUserId, String body, Instant now) {
        this.transactionId = transactionId;
        this.senderUserId = senderUserId;
        this.body = body;
        this.createdAt = now;
    }

    public Long getId() { return id; }

    public Long getTransactionId() { return transactionId; }

    public Long getSenderUserId() { return senderUserId; }

    public String getBody() { return body; }

    public Instant getCreatedAt() { return createdAt; }
}
