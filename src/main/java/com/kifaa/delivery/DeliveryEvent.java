package com.kifaa.delivery;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

@Entity
@Immutable
@Table(name = "delivery_events")
public class DeliveryEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false)
    private Long transactionId;

    @Column(name = "event_type", nullable = false)
    private String eventType;

    @Column(name = "actor_user_id", nullable = false)
    private Long actorUserId;

    private String note;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected DeliveryEvent() {
    }

    public DeliveryEvent(Long transactionId, String eventType, Long actorUserId, String note, Instant now) {
        this.transactionId = transactionId;
        this.eventType = eventType;
        this.actorUserId = actorUserId;
        this.note = note == null ? null : note.substring(0, Math.min(500, note.length()));
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public String getEventType() { return eventType; }
    public Long getActorUserId() { return actorUserId; }
    public String getNote() { return note; }
    public Instant getCreatedAt() { return createdAt; }
}
