package com.kifaa.identityaccess.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.commission.referral.ReferralRelationshipRepository;
import com.kifaa.identityaccess.domain.Role;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.RoleRepository;
import com.kifaa.identityaccess.repository.TrustedDeviceRepository;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.web.AuthDtos.LoginRequest;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Verrouillage progressif : 4 échecs → 10 min ; 4 nouveaux échecs → 20 min ;
 * 4 de plus → compte bloqué jusqu'au service client. Une connexion réussie remet les compteurs à zéro.
 */
class LoginLockoutTest {

    /** Horloge réglable : permet de « faire passer » les minutes de blocage. */
    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-07T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final MutableClock clock = new MutableClock();
    private UserRepository users;
    private UserSessionRepository sessions;
    private AuthService auth;
    private User user;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        sessions = mock(UserSessionRepository.class);
        when(sessions.save(any())).thenAnswer(i -> i.getArgument(0));
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("dummy");
        when(encoder.matches(anyString(), anyString())).thenAnswer(i -> ("hash:" + i.getArgument(0)).equals(i.getArgument(1)));
        KifaaProperties props = new KifaaProperties(new KifaaProperties.Security("x", 15, 7, 5, 30, 10, 5, 120, 20, List.of(),
                4, List.of(10, 20)), null, null, null, null, null);
        TrustedDeviceRepository devices = mock(TrustedDeviceRepository.class);
        when(devices.findByUserIdAndDeviceId(any(), any())).thenReturn(Optional.empty());
        when(devices.findByUserIdOrderByLastSeenAtDesc(any())).thenReturn(List.of());
        auth = new AuthService(users, mock(UserProfileRepository.class), mock(RoleRepository.class), sessions, devices,
                mock(BusinessProfileRepository.class), mock(ReferralRelationshipRepository.class), mock(OtpService.class),
                mock(JwtService.class), encoder, mock(UserSummaryAssembler.class), mock(AuditService.class), props, clock);
        user = new User("KF00000001", "P0000001", "awa@example.test", "+237690000000", "hash:GoodPassword1",
                User.AccountType.INDIVIDUAL, clock.now);
        ReflectionTestUtils.setField(user, "id", 7L);
        when(users.findByEmailIgnoreCase("awa@example.test")).thenReturn(Optional.of(user));
    }

    private BusinessException fail() {
        return catchThrowableOfType(() -> auth.login(new LoginRequest("awa@example.test", "WrongPassword1", "dev", null), "ip", "ua"),
                BusinessException.class);
    }

    private BusinessException failTimes(int n) {
        BusinessException last = null;
        for (int i = 0; i < n; i++) {
            last = fail();
        }
        return last;
    }

    @Test
    void fourFailuresLockForTenMinutesThenTwentyThenBlock() {
        assertThat(failTimes(3).getCode()).isEqualTo("INVALID_CREDENTIALS");
        BusinessException first = fail();
        assertThat(first.getCode()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(first.getDetails()).containsEntry("minutes", "10");

        // pendant le blocage, même le bon mot de passe est refusé et rien n'est compté
        BusinessException during = catchThrowableOfType(() -> auth.login(
                new LoginRequest("awa@example.test", "GoodPassword1", "dev", null), "ip", "ua"), BusinessException.class);
        assertThat(during.getCode()).isEqualTo("ACCOUNT_LOCKED");

        clock.advance(Duration.ofMinutes(10));
        assertThat(failTimes(3).getCode()).isEqualTo("INVALID_CREDENTIALS");
        BusinessException second = fail();
        assertThat(second.getCode()).isEqualTo("ACCOUNT_LOCKED");
        assertThat(second.getDetails()).containsEntry("minutes", "20");

        clock.advance(Duration.ofMinutes(20));
        assertThat(failTimes(3).getCode()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(fail().getCode()).isEqualTo("ACCOUNT_LOGIN_BLOCKED");
        assertThat(user.isLoginBlocked()).isTrue();
        verify(sessions).revokeAll(7L, clock.now);

        // bloqué : même des heures plus tard et avec le bon mot de passe
        clock.advance(Duration.ofDays(2));
        BusinessException still = catchThrowableOfType(() -> auth.login(
                new LoginRequest("awa@example.test", "GoodPassword1", "dev", null), "ip", "ua"), BusinessException.class);
        assertThat(still.getCode()).isEqualTo("ACCOUNT_LOGIN_BLOCKED");
    }

    @Test
    void successfulLoginResetsTheLadder() {
        failTimes(4);
        clock.advance(Duration.ofMinutes(10));
        auth.login(new LoginRequest("awa@example.test", "GoodPassword1", "dev", null), "ip", "ua");
        assertThat(user.getLoginLockouts()).isZero();
        assertThat(failTimes(4).getDetails()).containsEntry("minutes", "10");
    }

    @Test
    void supportUnblockRestoresAccess() {
        failTimes(4);
        clock.advance(Duration.ofMinutes(10));
        failTimes(4);
        clock.advance(Duration.ofMinutes(20));
        failTimes(4);
        assertThat(user.isLoginBlocked()).isTrue();
        user.unblockLogin(clock.now);
        auth.login(new LoginRequest("awa@example.test", "GoodPassword1", "dev", null), "ip", "ua");
        assertThat(user.isLoginBlocked()).isFalse();
    }

    @Test
    void superAdminIsNeverBlockedPermanently() {
        Role superAdmin = mock(Role.class);
        when(superAdmin.getCode()).thenReturn(Role.SUPER_ADMIN);
        user.getRoles().add(superAdmin);
        for (int cycle = 0; cycle < 4; cycle++) {
            BusinessException e = failTimes(4);
            assertThat(e.getCode()).isEqualTo("ACCOUNT_LOCKED");
            clock.advance(Duration.ofMinutes(20));
        }
        assertThat(user.isLoginBlocked()).isFalse();
        verify(sessions, never()).revokeAll(any(), any());
    }
}
