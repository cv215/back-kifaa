package com.kifaa.kyc;

import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.document.StorageService;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.kyc.domain.IdentityVerification;
import com.kifaa.kyc.domain.IdentityVerification.ProfileType;
import com.kifaa.kyc.repository.BusinessProfileRepository;
import com.kifaa.kyc.repository.IdentityDocumentRepository;
import com.kifaa.kyc.repository.IdentityVerificationRepository;
import com.kifaa.kyc.service.KycService;
import com.kifaa.notification.UserNotifier;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Validation ou rejet des documents : l'utilisateur reçoit un avis (e-mail + push). */
class KycDecisionNoticeTest {

    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");

    private final IdentityVerificationRepository verifications = mock(IdentityVerificationRepository.class);
    private final UserNotifier notifier = mock(UserNotifier.class);
    private final KycService kyc = new KycService(verifications, mock(IdentityDocumentRepository.class),
            mock(BusinessProfileRepository.class), mock(UserRepository.class), mock(UserProfileRepository.class),
            mock(StorageService.class), mock(AuditService.class), mock(KifaaProperties.class),
            Clock.fixed(NOW, ZoneOffset.UTC), notifier);

    private void pending(long id, ProfileType type) {
        IdentityVerification v = new IdentityVerification(7L, type, NOW);
        v.submit(NOW);
        when(verifications.findById(id)).thenReturn(Optional.of(v));
    }

    @Test
    void approvedBusinessIsNotified() {
        pending(1L, ProfileType.BUSINESS);
        kyc.decide(99L, 1L, true, null);
        verify(notifier).notifyAt(eq("/app/verification"), eq(7L), eq("Documents validés / Documents approved"),
                contains("Entreprise vérifiée"));
    }

    @Test
    void rejectionTellsTheReason() {
        pending(2L, ProfileType.SUPPLIER);
        kyc.decide(99L, 2L, false, "Pièce illisible");
        verify(notifier).notifyAt(eq("/app/verification"), eq(7L), eq("Documents refusés / Documents rejected"),
                contains("Motif : Pièce illisible"));
    }
}
