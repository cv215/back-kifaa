package com.kifaa.ledger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class JournalDraftTest {

    @Test
    void acceptsBalancedJournal() {
        var j = new JournalDraft("TX_RELEASE", "k", "d").debit("A", 102_500).credit("B", 97_500).credit("C", 5_000);
        assertThatCode(j::validate).doesNotThrowAnyException();
    }

    @Test
    void rejectsUnbalancedJournal() {
        var j = new JournalDraft("X", "k", "d").debit("A", 100).credit("B", 99);
        assertThatThrownBy(j::validate).isInstanceOf(JournalDraft.UnbalancedJournalException.class);
    }

    @Test
    void rejectsSingleLine() {
        var j = new JournalDraft("X", "k", "d").debit("A", 100);
        assertThatThrownBy(j::validate).isInstanceOf(JournalDraft.UnbalancedJournalException.class);
    }

    @Test
    void rejectsNegativeAmountsAndIgnoresZero() {
        assertThatThrownBy(() -> new JournalDraft("X", "k", "d").debit("A", -1)).isInstanceOf(IllegalArgumentException.class);
        var j = new JournalDraft("X", "k", "d").debit("A", 10).credit("B", 10).credit("C", 0);
        assertThat(j.lines()).hasSize(2);
    }

    @Test
    void requiresIdempotencyKey() {
        assertThatThrownBy(() -> new JournalDraft("X", " ", "d")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void balanceFollowsNormalSide() {
        assertThat(AccountKind.USER_AVAILABLE.balance(30, 100)).isEqualTo(70);
        assertThat(AccountKind.PROVIDER_CLEARING.balance(100, 30)).isEqualTo(70);
    }
}
