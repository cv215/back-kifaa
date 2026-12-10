package com.kifaa.transaction.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TransactionStatusTest {

    @Test
    void disputedTransactionCanOnlyEndByDecision() {
        assertThat(TransactionStatus.DISPUTED.allowedNext())
                .containsExactlyInAnyOrder(TransactionStatus.COMPLETED, TransactionStatus.REFUNDED);
    }

    @Test
    void termsAreLockedOncePaid() {
        assertThat(TransactionStatus.FUNDED.termsEditable()).isFalse();
        assertThat(TransactionStatus.SHIPPED.termsEditable()).isFalse();
        assertThat(TransactionStatus.AWAITING_PAYMENT.termsEditable()).isTrue();
    }

    @Test
    void cannotSkipPayment() {
        assertThat(TransactionStatus.AWAITING_PAYMENT.canMoveTo(TransactionStatus.SHIPPED)).isFalse();
        assertThat(TransactionStatus.PENDING_ACCEPTANCE.canMoveTo(TransactionStatus.FUNDED)).isFalse();
    }

    @Test
    void finalStatesAreTerminal() {
        for (TransactionStatus s : new TransactionStatus[]{TransactionStatus.COMPLETED, TransactionStatus.REFUNDED,
                TransactionStatus.CANCELLED, TransactionStatus.REFUSED}) {
            assertThat(s.allowedNext()).isEmpty();
        }
    }

    @Test
    void disputeWindow() {
        assertThat(TransactionStatus.RECEIVED.disputeAllowed()).isTrue();
        assertThat(TransactionStatus.AWAITING_PAYMENT.disputeAllowed()).isFalse();
        assertThat(TransactionStatus.COMPLETED.disputeAllowed()).isFalse();
    }
}
