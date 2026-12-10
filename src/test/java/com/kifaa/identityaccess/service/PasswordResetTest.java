package com.kifaa.identityaccess.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.commission.referral.ReferralRelationshipRepository;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.RoleRepository;
import com.kifaa.identityaccess.repository.TrustedDeviceRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.web.AuthDtos.ResetPasswordRequest;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

/** Mot de passe oublié : pas d'énumération des comptes, code obligatoire, sessions révoquées. */
class PasswordResetTest {

    private final Instant now = Instant.parse("2026-12-07T10:00:00Z");
    private UserRepository users;
    private UserSessionRepository sessions;
    private OtpService otp;
    private PasswordEncoder encoder;
    private AuthService auth;
    private User user;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        sessions = mock(UserSessionRepository.class);
        otp = mock(OtpService.class);
        encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenAnswer(i -> "hash:" + i.getArgument(0));
        auth = new AuthService(users, mock(UserProfileRepository.class), mock(RoleRepository.class), sessions,
                mock(TrustedDeviceRepository.class), mock(BusinessProfileRepository.class),
                mock(ReferralRelationshipRepository.class), otp, mock(JwtService.class), encoder,
                mock(UserSummaryAssembler.class), mock(AuditService.class), null, Clock.fixed(now, ZoneOffset.UTC));
        user = new User("KF00000001", "P0000001", "awa@example.test", "+237690000000", "hash:OldPassword1",
                User.AccountType.INDIVIDUAL, now);
        when(users.findByEmailIgnoreCase("awa@example.test")).thenReturn(Optional.of(user));
        when(users.findByPhone("+237690000000")).thenReturn(Optional.of(user));
    }

    @Test
    void unknownAccountGetsTheSameAnswerAndNoCode() {
        when(users.findByEmailIgnoreCase("nobody@example.test")).thenReturn(Optional.empty());
        assertThat(auth.requestPasswordReset("nobody@example.test").channel()).isEqualTo("EMAIL");
        verify(otp, never()).issue(any(), any(), any(), any());
    }

    @Test
    void codeAlwaysGoesToTheVerifiedEmailEvenWithAnSmsProvider() {
        // Le numéro n'est pas vérifié : même avec un prestataire SMS, le code part sur l'e-mail du compte.
        when(otp.smsAvailable()).thenReturn(true);
        assertThat(auth.requestPasswordReset("awa@example.test").channel()).isEqualTo("EMAIL");
        assertThat(auth.requestPasswordReset("+237 690 000 000").channel()).isEqualTo("EMAIL");
        verify(otp, org.mockito.Mockito.times(2)).issue(user, Purpose.PASSWORD_RESET, Channel.EMAIL, null);
        verify(otp, org.mockito.Mockito.never()).issue(user, Purpose.PASSWORD_RESET, Channel.SMS, null);
    }

    @Test
    void withoutSmsProviderAPhoneIdentifierGetsTheCodeByEmail() {
        when(otp.smsAvailable()).thenReturn(false);
        assertThat(auth.requestPasswordReset("+237 690 000 000").channel()).isEqualTo("EMAIL");
        verify(otp).issue(user, Purpose.PASSWORD_RESET, Channel.EMAIL, null);
        // même réponse pour un numéro inconnu : l'existence du compte n'est pas révélée
        when(users.findByPhone("+237699999999")).thenReturn(Optional.empty());
        assertThat(auth.requestPasswordReset("+237 699 999 999").channel()).isEqualTo("EMAIL");
    }

    @Test
    void throttlingIsNotRevealed() {
        doThrow(new BusinessException("OTP_TOO_MANY_REQUESTS", HttpStatus.TOO_MANY_REQUESTS, "Too many"))
                .when(otp).issue(any(), any(), any(), any());
        assertThat(auth.requestPasswordReset("awa@example.test").channel()).isEqualTo("EMAIL");
    }

    @Test
    void suspendedAccountReceivesNoCode() {
        user.setStatus(User.Status.SUSPENDED);
        auth.requestPasswordReset("awa@example.test");
        verify(otp, never()).issue(any(), any(), any(), any());
    }

    @Test
    void accountBlockedAfterRepeatedFailuresCannotResetAlone() {
        user.registerFailedLogin(1, List.of(), true, now); // aucun palier temporaire : blocage direct
        assertThat(user.isLoginBlocked()).isTrue();
        assertThat(auth.requestPasswordReset("awa@example.test").channel()).isEqualTo("EMAIL");
        verify(otp, never()).issue(any(), any(), any(), any());
        assertThatThrownBy(() -> auth.resetPassword(new ResetPasswordRequest("awa@example.test", "123456", "NewPassword9")))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OTP_INVALID");
    }

    @Test
    void validCodeChangesPasswordUnlocksAndRevokesAllSessions() {
        user.registerFailedLogin(1, List.of(15), true, now);
        assertThat(user.isLocked(now)).isTrue();
        auth.resetPassword(new ResetPasswordRequest("awa@example.test", "123456", "NewPassword9"));
        verify(otp).verify(user, Purpose.PASSWORD_RESET, "123456", null);
        assertThat(user.getPasswordHash()).isEqualTo("hash:NewPassword9");
        assertThat(user.isLocked(now)).isFalse();
        verify(sessions).revokeAll(eq(user.getId()), eq(now));
    }

    @Test
    void invalidCodeLeavesPasswordUntouched() {
        doThrow(BusinessException.badRequest("OTP_INVALID", "Invalid or expired code"))
                .when(otp).verify(eq(user), eq(Purpose.PASSWORD_RESET), eq("000000"), isNull());
        assertThatThrownBy(() -> auth.resetPassword(new ResetPasswordRequest("awa@example.test", "000000", "NewPassword9")))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OTP_INVALID");
        assertThat(user.getPasswordHash()).isEqualTo("hash:OldPassword1");
        verify(sessions, never()).revokeAll(any(), any());
    }

    @Test
    void unknownAccountOnResetGetsTheGenericCodeError() {
        when(users.findByEmailIgnoreCase("nobody@example.test")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> auth.resetPassword(new ResetPasswordRequest("nobody@example.test", "123456", "NewPassword9")))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OTP_INVALID");
    }

    @Test
    void lockedAccountCannotOpenASessionThroughDeviceVerification() {
        user.registerFailedLogin(1, List.of(15), true, now); // verrou temporaire de 15 min
        assertThatThrownBy(() -> auth.verifyDevice(new com.kifaa.identityaccess.web.AuthDtos.DeviceVerifyRequest(
                "awa@example.test", "dev-1", "123456", null), "127.0.0.1", "test"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OTP_INVALID");
        verify(otp, never()).verify(any(), any(), anyString(), any());
    }
}
