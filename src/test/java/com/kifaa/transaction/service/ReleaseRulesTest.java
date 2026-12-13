package com.kifaa.transaction.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.commission.service.CommissionService;
import com.kifaa.delivery.DeliveryEventRepository;
import com.kifaa.delivery.HandoverOtpRepository;
import com.kifaa.dispute.DisputeRepository;
import com.kifaa.escrow.FundsControlService;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.notification.UserNotifier;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.repository.TransactionRepository;
import com.kifaa.transaction.repository.TransactionStatusHistoryRepository;
import com.kifaa.transaction.repository.TransactionTermsVersionRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Critère obligatoire : aucune libération automatique lorsqu'un litige valide est ouvert. */
class ReleaseRulesTest {

    private final Instant now = Instant.parse("2026-12-06T12:00:00Z");
    private final TransactionRepository txRepo = mock(TransactionRepository.class);
    private final DisputeRepository disputes = mock(DisputeRepository.class);
    private final FundsControlService funds = mock(FundsControlService.class);

    private TransactionService service() {
        KifaaProperties props = new KifaaProperties(null, null, new KifaaProperties.Transaction(24, "0 * * * * *"),
                null, null, null);
        return new TransactionService(txRepo, mock(TransactionTermsVersionRepository.class),
                mock(TransactionStatusHistoryRepository.class), mock(DeliveryEventRepository.class),
                mock(HandoverOtpRepository.class), mock(com.kifaa.delivery.DeliveryProofRepository.class),
                mock(com.kifaa.document.StorageService.class), disputes, mock(UserRepository.class), mock(CommissionService.class),
                funds, mock(FinanceGuard.class), mock(UserNotifier.class), mock(AuditService.class),
                mock(AppEnvironment.class), props, Clock.fixed(now, ZoneOffset.UTC),
                mock(com.kifaa.risk.UnverifiedPricing.class));
    }

    private Transaction receivedTx(Instant receivedAt) {
        Transaction tx = new Transaction("TX-1", Transaction.Type.PURCHASE, 1L, 2L, 1L, "SANDBOX", receivedAt);
        tx.moveTo(TransactionStatus.AWAITING_PAYMENT, receivedAt);
        tx.moveTo(TransactionStatus.FUNDED, receivedAt);
        tx.moveTo(TransactionStatus.SHIPPED, receivedAt);
        tx.markReceived(receivedAt, receivedAt.plusSeconds(24 * 3600));
        return tx;
    }

    @Test
    void doesNotReleaseBeforeSecurityWindow() {
        Transaction tx = receivedTx(now.minusSeconds(3600));
        when(txRepo.lockById(any())).thenReturn(Optional.of(tx));
        assertThat(service().releaseIfEligible(10L)).isFalse();
        verify(funds, never()).release(any(), any(), any());
    }

    @Test
    void doesNotReleaseWhenDisputeIsOpen() {
        Transaction tx = receivedTx(now.minusSeconds(25 * 3600));
        when(txRepo.lockById(any())).thenReturn(Optional.of(tx));
        when(disputes.existsByTransactionIdAndStatus(any(), any())).thenReturn(true);
        assertThat(service().releaseIfEligible(10L)).isFalse();
        verify(funds, never()).release(any(), any(), any());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.RECEIVED);
    }

    @Test
    void disputedStatusIsNeverReleasedAutomatically() {
        Transaction tx = receivedTx(now.minusSeconds(25 * 3600));
        tx.moveTo(TransactionStatus.DISPUTED, now);
        when(txRepo.lockById(any())).thenReturn(Optional.of(tx));
        assertThat(service().releaseIfEligible(10L)).isFalse();
        verify(funds, never()).release(any(), any(), any());
    }

    @Test
    void categoryFollowsInitiatorProfile() {
        assertThat(TransactionService.categoryFor(Transaction.Type.PURCHASE, TransactionService.PartyRole.CLIENT))
                .isEqualTo("PURCHASE_BY_CLIENT");
        assertThat(TransactionService.categoryFor(Transaction.Type.SERVICE, TransactionService.PartyRole.CLIENT))
                .isEqualTo("SERVICE_SALE");
    }
}
