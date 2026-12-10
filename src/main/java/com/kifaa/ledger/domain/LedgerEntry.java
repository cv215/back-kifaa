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
@Table(name = "ledger_entries")
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "journal_id", nullable = false)
    private Long journalId;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(nullable = false)
    private String direction;

    @Column(nullable = false)
    private long amount;

    @Column(nullable = false)
    private String currency;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected LedgerEntry() {
    }

    public LedgerEntry(Long journalId, Long accountId, String direction, long amount, Instant createdAt) {
        this.journalId = journalId;
        this.accountId = accountId;
        this.direction = direction;
        this.amount = amount;
        this.currency = "XAF";
        this.createdAt = createdAt;
    }

    public Long getId() { return id; }
    public Long getJournalId() { return journalId; }
    public Long getAccountId() { return accountId; }
    public String getDirection() { return direction; }
    public long getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
}
