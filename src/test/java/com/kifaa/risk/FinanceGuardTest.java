package com.kifaa.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Client, fournisseur et entreprise : e-mail vérifié et photo de profil suffisent, sans dossier de documents. */
class FinanceGuardTest {

    private static final Instant NOW = Instant.parse("2026-12-11T10:00:00Z");

    private final UserRepository users = mock(UserRepository.class);
    private final KifaaProperties props = mock(KifaaProperties.class);
    private final UserProfileRepository profiles = mock(UserProfileRepository.class);
    private final FinanceGuard guard = new FinanceGuard(users, props, profiles);

    @BeforeEach
    void kycRequired() {
        when(props.risk()).thenReturn(new KifaaProperties.Risk(true, null));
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
    void everyProfileWithPhotoActsWithoutVerifiedDocuments() {
        for (User.AccountType type : new User.AccountType[] {User.AccountType.INDIVIDUAL, User.AccountType.BUSINESS}) {
            user(type);
            photo(true);
            assertThat(guard.requireEligible(1L, false)).isNotNull();   // client ou entreprise
            assertThat(guard.requireEligible(1L, true)).isNotNull();    // fournisseur
        }
    }

    @Test
    void withoutPhotoEveryProfileIsAskedForIt() {
        for (User.AccountType type : new User.AccountType[] {User.AccountType.INDIVIDUAL, User.AccountType.BUSINESS}) {
            user(type);
            photo(false);
            for (boolean asSupplier : new boolean[] {false, true}) {
                assertThatThrownBy(() -> guard.requireEligible(1L, asSupplier))
                        .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("PROFILE_PHOTO_REQUIRED"));
            }
        }
    }

    @Test
    void depositNeedsNeitherDocumentsNorPhoto() {
        for (User.AccountType type : new User.AccountType[] {User.AccountType.INDIVIDUAL, User.AccountType.BUSINESS}) {
            user(type);
            photo(false);
            assertThat(guard.requireEligibleForDeposit(1L)).isNotNull();
        }
    }

    @Test
    void depositStillNeedsVerifiedEmail() {
        user(User.AccountType.INDIVIDUAL).setEmailVerified(false);
        photo(false);
        assertThatThrownBy(() -> guard.requireEligibleForDeposit(1L))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("CONTACT_NOT_VERIFIED"));
    }

    @Test
    void emailMustStillBeVerified() {
        user(User.AccountType.INDIVIDUAL).setEmailVerified(false);
        photo(true);
        assertThatThrownBy(() -> guard.requireEligible(1L, false))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("CONTACT_NOT_VERIFIED"));
    }
}
