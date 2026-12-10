package com.kifaa.payment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

/** Journal brut des notifications prestataires. L'unicité (prestataire, eventId) empêche tout double traitement. */
@Entity
@Table(name = "payment_webhook_events")
public class PaymentWebhookEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "provider_code", nullable = false, updatable = false)
    private String providerCode;

    @Column(name = "event_id", nullable = false, updatable = false)
    private String eventId;

    @Column(nullable = false, updatable = false)
    private String payload;

    @Column(name = "signature_valid", nullable = false, updatable = false)
    private boolean signatureValid;

    @Column(name = "processed_at")
    private Instant processedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected PaymentWebhookEvent() {
    }

    public PaymentWebhookEvent(String providerCode, String eventId, String payload, boolean signatureValid, Instant now) {
        this.providerCode = providerCode;
        this.eventId = eventId;
        this.payload = payload;
        this.signatureValid = signatureValid;
        this.createdAt = now;
    }

    public void processed(Instant now) {
        this.processedAt = now;
    }

    public Long getId() { return id; }
}
