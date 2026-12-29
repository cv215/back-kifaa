package com.kifaa.payout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.finance.domain.FinancialFormulas;
import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.OtpService;
import com.kifaa.notification.UserNotifier;
import com.kifaa.payment.provider.PaymentProviderAdapter;
import com.kifaa.payment.provider.ProviderRegistry;
import com.kifaa.risk.FinanceGuard;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.DataEncryptionService;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Retrait direct vers un numéro saisi : format du numéro, code envoyé par e-mail et lié au numéro et au montant. */
class DirectPayoutTest {

    private final OtpService otp = mock(OtpService.class);
    private final FinancialEngine engine = mock(FinancialEngine.class);
    private final ProviderRegistry providers = mock(ProviderRegistry.class);
    private final FinanceGuard guard = mock(FinanceGuard.class);
    private final UserRepository users = mock(UserRepository.class);
    private final User user = mock(User.class);
    private PayoutService service;

    @BeforeEach
    void setUp() {
        service = new PayoutService(mock(PayoutRepository.class), mock(PayoutDestinationRepository.class), users, otp, engine,
                providers, guard, mock(DataEncryptionService.class), mock(UserNotifier.class),
                mock(AuditService.class), mock(AppEnvironment.class), Clock.systemUTC(), mock(UserProfileRepository.class));
        when(user.getEmail()).thenReturn("tester@example.test");
        when(guard.requireEligible(1L, false)).thenReturn(user);
        when(users.findById(1L)).thenReturn(Optional.of(user));
        PaymentProviderAdapter provider = mock(PaymentProviderAdapter.class);
        when(user.getAccountType()).thenReturn(User.AccountType.INDIVIDUAL);
        // client : commission KIFAA 2 % de 125 000 = 2 500 ; SasPay reçoit 122 500 et y prélève 1 838 ; reçu 120 662
        java.math.BigDecimal rate = FinancialFormulas.WITHDRAWAL_RATE_INDIVIDUAL;
        when(engine.withdrawalSentAmount(125_000, rate)).thenReturn(122_500L);
        when(provider.estimatePayoutFee("MTN_MOMO", 122_500)).thenReturn(java.util.OptionalLong.of(1_838L));
        when(providers.forMethod("MTN_MOMO")).thenReturn(provider);
        when(engine.previewWithdrawal(1L, 125_000, rate, 1_838)).thenReturn(new FinancialEngine.WithdrawalPlan(
                FinancialFormulas.withdrawal(200_000, 125_000, rate, 1_838, java.math.RoundingMode.HALF_UP), 200_000, null));
    }

    @Test
    void anyMobileMoneyNumberIsAcceptedAndNormalised() {
        assertThat(PayoutService.normalizeAccount("MTN_MOMO", "237 690 12-34-56")).isEqualTo("+237690123456");
        assertThat(PayoutService.normalizeAccount("ORANGE_MONEY", "+237655000111")).isEqualTo("+237655000111");
        assertThat(PayoutService.normalizeAccount("CARD", "4111 1111 1111 1111")).isEqualTo("4111111111111111");
    }

    @Test
    void invalidNumbersAndMethodsAreRefused() {
        assertThatThrownBy(() -> PayoutService.normalizeAccount("MTN_MOMO", "abc"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_ACCOUNT");
        assertThatThrownBy(() -> PayoutService.normalizeAccount("CARD", "1234"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_ACCOUNT");
        assertThatThrownBy(() -> PayoutService.normalizeAccount("SANDBOX", "+237690123456"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_METHOD");
    }

    @Test
    void confirmationCodeIsSentByEmailAndBoundToNumberAndAmount() {
        String sentTo = service.sendDirectCode(1L, "MTN_MOMO", "237690123456", 125_000);

        assertThat(sentTo).isEqualTo("t***@example.test");
        ArgumentCaptor<String> context = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(otp).issue(eq(user), eq(Purpose.PAYOUT_CONFIRMATION), eq(Channel.EMAIL), context.capture(), anyString(), detail.capture());
        assertThat(detail.getValue()).contains("125 000 FCFA").contains("•••3456").contains("2 500 FCFA").contains("1 838 FCFA")
                .contains("120 662 FCFA").doesNotContainPattern("\\d{6}");

        // le même code ne vaut que pour ce numéro et ce montant
        service.verifyDirectCode(1L, "MTN_MOMO", "+237690123456", 125_000, "123456");
        verify(otp).verify(user, Purpose.PAYOUT_CONFIRMATION, "123456", context.getValue());
        service.verifyDirectCode(1L, "MTN_MOMO", "+237690123456", 125_001, "123456");
        verify(otp, never()).verify(eq(user), eq(Purpose.PAYOUT_CONFIRMATION), eq("654321"), any());
        ArgumentCaptor<String> other = ArgumentCaptor.forClass(String.class);
        verify(otp, org.mockito.Mockito.times(2)).verify(eq(user), eq(Purpose.PAYOUT_CONFIRMATION), eq("123456"), other.capture());
        assertThat(other.getAllValues().get(1)).isNotEqualTo(context.getValue());
    }

    @Test
    void noCodeIsSentBelowTheMinimum() {
        assertThatThrownBy(() -> service.sendDirectCode(1L, "MTN_MOMO", "+237690123456", PayoutService.MIN_AMOUNT - 1))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("PAYOUT_BELOW_MINIMUM");
        verify(otp, never()).issue(any(), any(), any(), anyString(), anyString(), anyString());
        verify(engine, never()).previewWithdrawal(any(), anyLong(), any(), anyLong());
    }
}
