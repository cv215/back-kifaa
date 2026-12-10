package com.kifaa.ledger.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Brouillon d'écriture comptable en partie double, validé avant persistance.
 * Pur Java : aucune dépendance Spring/JPA, testable isolément.
 */
public final class JournalDraft {

    public enum Direction { DEBIT, CREDIT }

    public record Line(String accountCode, Direction direction, long amount) {
    }

    private final String journalType;
    private final String idempotencyKey;
    private final String description;
    private final List<Line> lines = new ArrayList<>();

    public JournalDraft(String journalType, String idempotencyKey, String description) {
        if (journalType == null || journalType.isBlank()) {
            throw new IllegalArgumentException("journalType required");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("idempotencyKey required");
        }
        this.journalType = journalType;
        this.idempotencyKey = idempotencyKey;
        this.description = description;
    }

    public JournalDraft debit(String accountCode, long amount) {
        return add(accountCode, Direction.DEBIT, amount);
    }

    public JournalDraft credit(String accountCode, long amount) {
        return add(accountCode, Direction.CREDIT, amount);
    }

    private JournalDraft add(String accountCode, Direction direction, long amount) {
        if (amount < 0) {
            throw new IllegalArgumentException("Negative amount");
        }
        if (amount == 0) {
            return this; // une ligne nulle n'a pas de sens comptable : ignorée
        }
        lines.add(new Line(accountCode, direction, amount));
        return this;
    }

    /** Lève une exception si le journal n'est pas équilibré ou vide. */
    public void validate() {
        if (lines.size() < 2) {
            throw new UnbalancedJournalException("A journal needs at least two lines");
        }
        long debits = 0;
        long credits = 0;
        for (Line l : lines) {
            if (l.direction() == Direction.DEBIT) {
                debits = Math.addExact(debits, l.amount());
            } else {
                credits = Math.addExact(credits, l.amount());
            }
        }
        if (debits != credits) {
            throw new UnbalancedJournalException("Unbalanced journal: debits=" + debits + " credits=" + credits);
        }
    }

    public String journalType() { return journalType; }
    public String idempotencyKey() { return idempotencyKey; }
    public String description() { return description; }
    public List<Line> lines() { return Collections.unmodifiableList(lines); }

    public static final class UnbalancedJournalException extends RuntimeException {
        public UnbalancedJournalException(String message) {
            super(message);
        }
    }
}
