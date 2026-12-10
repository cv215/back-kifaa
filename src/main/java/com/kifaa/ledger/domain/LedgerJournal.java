package com.kifaa.ledger.domain;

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
@Table(name = "ledger_journals")
public class LedgerJournal {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String reference;

    @Column(name = "idempotency_key", nullable = false)
    private String idempotencyKey;

    @Column(name = "journal_type", nullable = false)
    private String journalType;

    @Column(nullable = false)
    private String environment;

    @Column(name = "related_transaction_id")
    private Long relatedTransactionId;

    @Column(name = "related_reference")
    private String relatedReference;

    private String description;

    @Column(name = "reverses_journal_id")
    private Long reversesJournalId;

    @Column(name = "created_by_user_id")
    private Long createdByUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerJournal() {
    }

    public LedgerJournal(String reference, String idempotencyKey, String journalType, String environment,
                         Long relatedTransactionId, String relatedReference, String description,
                         Long reversesJournalId, Long createdByUserId, Instant createdAt) {
        this.reference = reference;
        this.idempotencyKey = idempotencyKey;
        this.journalType = journalType;
        this.environment = environment;
        this.relatedTransactionId = relatedTransactionId;
        this.relatedReference = relatedReference;
        this.description = description;
        this.reversesJournalId = reversesJournalId;
        this.createdByUserId = createdByUserId;
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public String getJournalType() { return journalType; }
    public String getEnvironment() { return environment; }
    public Long getRelatedTransactionId() { return relatedTransactionId; }
    public String getRelatedReference() { return relatedReference; }
    public String getDescription() { return description; }
    public Instant getCreatedAt() { return createdAt; }
}
