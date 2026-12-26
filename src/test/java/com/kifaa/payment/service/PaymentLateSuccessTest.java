package com.kifaa.payment.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialRuleService;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.notification.UserNotifier;
import com.kifaa.payment.domain.Payment;
import com.kifaa.payment.provider.PaymentProviderAdapter;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.provider.PaymentProviderAdapter.ProviderEvent;
import com.kifaa.payment.provider.ProviderRegistry;
import com.kifaa.payment.provider.SandboxPaymentProvider;
import com.kifaa.payment.repository.PaymentRepository;
import com.kifaa.payment.repository.PaymentWebhookEventRepository;
import com.kifaa.payout.PayoutService;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.transaction.service.TransactionService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Succès tardif : SasPay signale d'abord un échec, puis l'argent arrive. Le compte doit être crédité une seule fois,
 * que le succès arrive par notification, par la revérification automatique ou par le rapprochement admin.
 */
class PaymentLateSuccessTest {

    private static final String REF = "70cb06ea-4f71-4a4b-ad4b-cf21349d6995";
    private static final Instant NOW = Instant.parse("2026-12-26T08:00:00Z");

    private PaymentRepository payments;
    private PaymentWebhookEventRepository events;
    private FinancialEngine engine;
    private AuditService audit;
    private PaymentProviderAdapter saspay;
    private PaymentService service;
    private Payment payment;

    @BeforeEach
    void setUp() {
        payments = mock(PaymentRepository.class);
        events = mock(PaymentWebhookEventRepository.class);
        engine = mock(FinancialEngine.class);
        audit = mock(AuditService.class);
        saspay = mock(PaymentProviderAdapter.class);
        ProviderRegistry registry = mock(ProviderRegistry.class);
        when(registry.forCode("SASPAY")).thenReturn(saspay);
        when(saspay.failureReason(anyString())).thenReturn(Optional.of("Transaction non confirmée par le client."));
        when(events.save(any())).thenAnswer(i -> i.getArgument(0));
        service = new PaymentService(payments, events, registry, mock(SandboxPaymentProvider.class), engine,
                mock(FinancialRuleService.class), mock(LedgerService.class), mock(TransactionService.class),
                mock(PayoutService.class), mock(FinanceGuard.class), mock(UserNotifier.class), audit,
                mock(AppEnvironment.class), Clock.fixed(NOW, ZoneOffset.UTC), mock(UserProfileRepository.class));

        payment = new Payment("PAY-ABC", "k1", 7L, Payment.Purpose.DEPOSIT, null, "SASPAY", "MTN_MOMO", 1000, 0, "LIVE",
                NOW.minusSeconds(3600));
        payment.attachProviderReference(REF, NOW.minusSeconds(3600));
        when(payments.lockByProviderReference("SASPAY", REF)).thenReturn(Optional.of(payment));
        when(payments.findByReference("PAY-ABC")).thenReturn(Optional.of(payment));
    }

    private static ProviderEvent failed() {
        return new ProviderEvent(REF + ":transaction.failed", REF, Outcome.FAILED, 1000);
    }

    private static ProviderEvent success() {
        return new ProviderEvent(REF + ":transaction.success", REF, Outcome.SUCCEEDED, 1000, 35L, 965L, 1000L, "DEDUCTED");
    }

    @Test
    void successAfterFailureCreditsTheDepositor() {
        service.applyVerifiedStatus("SASPAY", failed(), "{}");
        assertThat(payment.getStatus()).isEqualTo("FAILED");

        service.applyVerifiedStatus("SASPAY", success(), "{}");

        assertThat(payment.getStatus()).isEqualTo("CONFIRMED");
        verify(engine).deposit(eq(7L), eq("PAY-ABC"), eq(REF), eq("SASPAY"), eq(1000L), eq(1000L), eq(965L), anyLong());
        verify(audit).log(any(), eq("PAYMENT_LATE_SUCCESS"), eq("Payment"), any(), anyString());
    }

    @Test
    void successAlreadyStoredWhileFailedIsReplayedOnce() {
        payment.setStatus(Payment.Status.FAILED, NOW);
        // la notification de succès avait été enregistrée mais écartée (ancien comportement)
        when(events.existsByProviderCodeAndEventId("SASPAY", REF + ":transaction.success")).thenReturn(true);

        service.applyVerifiedStatus("SASPAY", success(), "{}");
        service.applyVerifiedStatus("SASPAY", success(), "{}");

        assertThat(payment.getStatus()).isEqualTo("CONFIRMED");
        verify(engine, times(1)).deposit(anyLong(), anyString(), anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void confirmedPaymentIsNeverCreditedTwice() {
        service.applyVerifiedStatus("SASPAY", success(), "{}");
        when(events.existsByProviderCodeAndEventId("SASPAY", REF + ":transaction.success")).thenReturn(true);
        service.applyVerifiedStatus("SASPAY", success(), "{}");
        service.applyVerifiedStatus("SASPAY", failed(), "{}");

        assertThat(payment.getStatus()).isEqualTo("CONFIRMED");
        verify(engine, times(1)).deposit(anyLong(), anyString(), anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void adminReverifyCreditsWhenProviderSaysSuccess() {
        payment.setStatus(Payment.Status.FAILED, NOW);
        when(saspay.checkStatus(PaymentProviderAdapter.Kind.COLLECTION, REF)).thenReturn(Optional.of(success()));

        Payment p = service.reverify(1L, "PAY-ABC");

        assertThat(p.getStatus()).isEqualTo("CONFIRMED");
        verify(engine).deposit(eq(7L), eq("PAY-ABC"), eq(REF), eq("SASPAY"), eq(1000L), eq(1000L), eq(965L), anyLong());
    }

    @Test
    void adminReverifyDoesNothingWhileProviderHasNoFinalStatus() {
        payment.setStatus(Payment.Status.FAILED, NOW);
        when(saspay.checkStatus(PaymentProviderAdapter.Kind.COLLECTION, REF)).thenReturn(Optional.empty());

        assertThat(service.reverify(1L, "PAY-ABC").getStatus()).isEqualTo("FAILED");
        verify(engine, never()).deposit(anyLong(), anyString(), anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }
    @Test
    void attachingAnotherSuccessfulSasPayTransactionCreditsOnce() {
        payment.setStatus(Payment.Status.FAILED, NOW);
        String other = "b1b2c3d4-0000-4000-8000-000000000001";
        ProviderEvent ok = new ProviderEvent(other + ":transaction.success", other, Outcome.SUCCEEDED, 1000, 35L, 965L, 1000L, "DEDUCTED");
        when(payments.lockByProviderReference("SASPAY", other)).thenReturn(Optional.empty());

        Payment p = service.attachProviderTransaction(1L, "PAY-ABC", ok);

        assertThat(p.getStatus()).isEqualTo("CONFIRMED");
        assertThat(p.getProviderReference()).isEqualTo(other);
        verify(engine, times(1)).deposit(eq(7L), eq("PAY-ABC"), eq(other), eq("SASPAY"), eq(1000L), eq(1000L), eq(965L), anyLong());
        verify(audit).log(eq(1L), eq("PAYMENT_ATTACHED"), eq("Payment"), any(), anyString());
    }

    @Test
    void attachRefusesWrongAmountOrTransactionOfAnotherPayment() {
        payment.setStatus(Payment.Status.FAILED, NOW);
        String other = "b1b2c3d4-0000-4000-8000-000000000002";
        ProviderEvent wrongAmount = new ProviderEvent(other + ":transaction.success", other, Outcome.SUCCEEDED, 5000, 0L, 5000L, 5000L, "DEDUCTED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.attachProviderTransaction(1L, "PAY-ABC", wrongAmount))
                .hasMessageContaining("differs");

        Payment owner = new Payment("PAY-OTHER", "k2", 8L, Payment.Purpose.DEPOSIT, null, "SASPAY", "MTN_MOMO", 1000, 0, "LIVE", NOW);
        org.springframework.test.util.ReflectionTestUtils.setField(owner, "id", 99L);
        org.springframework.test.util.ReflectionTestUtils.setField(payment, "id", 1L);
        when(payments.lockByProviderReference("SASPAY", other)).thenReturn(Optional.of(owner));
        ProviderEvent taken = new ProviderEvent(other + ":transaction.success", other, Outcome.SUCCEEDED, 1000, 35L, 965L, 1000L, "DEDUCTED");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.attachProviderTransaction(1L, "PAY-ABC", taken))
                .hasMessageContaining("PAY-OTHER");
        verify(engine, never()).deposit(anyLong(), anyString(), anyString(), anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }
}
