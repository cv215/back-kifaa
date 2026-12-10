package com.kifaa.identityaccess.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.identityaccess.domain.OtpChallenge;
import com.kifaa.identityaccess.domain.OtpChallenge.Channel;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.OtpChallengeRepository;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.config.KifaaProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Sans prestataire SMS, les codes prévus par SMS partent par e-mail (sauf la vérification du téléphone). */
class OtpChannelFallbackTest {

    private final OtpChallengeRepository repo = mock(OtpChallengeRepository.class);
    private final NotificationSender sender = mock(NotificationSender.class);
    private OtpService otp;
    private User user;

    @BeforeEach
    void setUp() {
        Instant now = Instant.parse("2026-12-08T10:00:00Z");
        KifaaProperties props = mock(KifaaProperties.class);
        when(props.security()).thenReturn(new KifaaProperties.Security("x".repeat(64), 15, 30, 5, 15, 10, 5, 120, 20,
                List.of(), 5, List.of(1, 5, 15)));
        when(repo.countRecent(any(), any(), any())).thenReturn(0L);
        when(repo.findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(any(), any())).thenReturn(Optional.empty());
        when(repo.save(any(OtpChallenge.class))).thenAnswer(i -> i.getArgument(0));
        otp = new OtpService(repo, sender, props, Clock.fixed(now, ZoneOffset.UTC));
        user = new User("KF00000001", "P0000001", "awa@example.test", "+237690000000", "hash", User.AccountType.INDIVIDUAL, now);
    }

    @Test
    void newDeviceCodeGoesByEmailWhenNoSmsProvider() {
        OtpChallenge c = otp.issue(user, Purpose.NEW_DEVICE, Channel.SMS, "device-1");
        assertThat(c.getChannel()).isEqualTo(Channel.EMAIL);
        verify(sender).sendEmail(eq("awa@example.test"), anyString(), anyString());
        verify(sender, never()).sendSms(anyString(), anyString());
    }

    @Test
    void phoneVerificationStaysOnSms() {
        OtpChallenge c = otp.issue(user, Purpose.PHONE_VERIFICATION, Channel.SMS, null);
        assertThat(c.getChannel()).isEqualTo(Channel.SMS);
        verify(sender).sendSms(eq("+237690000000"), anyString());
        verify(sender, never()).sendEmail(anyString(), anyString(), anyString());
    }

    @Test
    void smsIsUsedOnceAProviderIsAvailable() {
        when(sender.smsAvailable()).thenReturn(true);
        assertThat(otp.issue(user, Purpose.NEW_DEVICE, Channel.SMS, "device-1").getChannel()).isEqualTo(Channel.SMS);
        verify(sender).sendSms(eq("+237690000000"), anyString());
    }
}
