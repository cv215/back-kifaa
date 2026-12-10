package com.kifaa.transaction.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "transaction_status_history")
public class TransactionStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "from_status")
    private TransactionStatus fromStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false)
    private TransactionStatus toStatus;

    @Column(name = "actor_user_id")
    private Long actorUserId;

    private String comment;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected TransactionStatusHistory() {
    }

    public TransactionStatusHistory(Long transactionId, TransactionStatus from, TransactionStatus to, Long actorUserId,
                                    String comment, Instant now) {
        this.transactionId = transactionId;
        this.fromStatus = from;
        this.toStatus = to;
        this.actorUserId = actorUserId;
        this.comment = comment == null ? null : comment.substring(0, Math.min(500, comment.length()));
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public TransactionStatus getFromStatus() { return fromStatus; }
    public TransactionStatus getToStatus() { return toStatus; }
    public Long getActorUserId() { return actorUserId; }
    public String getComment() { return comment; }
    public Instant getCreatedAt() { return createdAt; }
}
