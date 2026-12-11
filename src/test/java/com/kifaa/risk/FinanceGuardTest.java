package com.kifaa.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Client particulier : la photo de profil suffit. Fournisseur et entreprise : dossier de vérification validé. */
class FinanceGuardTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");

    private final UserRepository users = mock(UserRepository.class);
    private final KycStatusPort kyc = mock(KycStatusPort.class);
    private final KifaaProperties props = mock(KifaaProperties.class);
    private final UserProfileRepository profiles = mock(UserProfileRepository.class);
    private final FinanceGuard guard = new FinanceGuard(users, kyc, props, profiles);

    @BeforeEach
    void kycRequired() {
        when(props.risk()).thenReturn(new KifaaProperties.Risk(true));
    }

    private User user(User.AccountType type) {
        User u = new User("KF1", "R1", "a@example.com", "+237600000000", "h", type, NOW);
        u.setEmailVerified(true);
        when(users.findById(1L)).thenReturn(Optional.of(u));
        return u;
    }

    private void photo(boolean present) {
        UserProfile p = new UserProfile(1L, "A", "B", "CM", "Douala", "fr", NOW);
        if (present) {
            p.setAvatar("avatars/1/x", "image/jpeg", NOW);
        }
        when(profiles.findByUserId(1L)).thenReturn(Optional.of(p));
    }

    @Test
    void clientWithPhotoNeedsNoDocuments() {
        user(User.AccountType.INDIVIDUAL);
        photo(true);
        assertThat(guard.requireEligible(1L, false)).isNotNull();
        verify(kyc, never()).isVerified(1L);
    }

    @Test
    void clientWithoutPhotoIsAskedForIt() {
        user(User.AccountType.INDIVIDUAL);
        photo(false);
        assertThatThrownBy(() -> guard.requireEligible(1L, false))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("PROFILE_PHOTO_REQUIRED"));
    }

    @Test
    void supplierStillNeedsVerifiedDocuments() {
        user(User.AccountType.INDIVIDUAL);
        photo(true);
        when(kyc.isVerifiedAsSupplier(1L)).thenReturn(false);
        assertThatThrownBy(() -> guard.requireEligible(1L, true))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("SUPPLIER_KYC_REQUIRED"));
    }

    @Test
    void businessAccountStillNeedsVerifiedDocuments() {
        user(User.AccountType.BUSINESS);
        photo(true);
        when(kyc.isVerified(1L)).thenReturn(false);
        assertThatThrownBy(() -> guard.requireEligible(1L, false))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("KYC_REQUIRED"));
    }
}
