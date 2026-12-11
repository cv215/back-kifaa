package com.kifaa.risk;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import org.springframework.stereotype.Component;

/**
 * Contrôles préalables à toute opération financière (CDC §15).
 * L'exigence d'identification est paramétrable (D14) ; la vérification de l'e-mail est exigée par le CDC §5.1.
 * Particulier en mode client : la photo de profil suffit (décision du 11/12/2026), sans dossier de documents.
 * Fournisseur et compte entreprise : dossier de vérification validé, comme avant.
 */
@Component
public class FinanceGuard {

    private final UserRepository users;
    private final KycStatusPort kyc;
    private final KifaaProperties props;
    private final UserProfileRepository profiles;

    public FinanceGuard(UserRepository users, KycStatusPort kyc, KifaaProperties props, UserProfileRepository profiles) {
        this.users = users;
        this.kyc = kyc;
        this.props = props;
        this.profiles = profiles;
    }

    public User requireEligible(Long userId, boolean asSupplier) {
        User u = users.findById(userId).orElseThrow();
        if (u.getStatus() != User.Status.ACTIVE) {
            throw BusinessException.forbidden("ACCOUNT_SUSPENDED", "Account is not active");
        }
        if (u.getAccountType() == User.AccountType.STAFF) {
            throw BusinessException.forbidden("STAFF_CANNOT_TRANSACT", "Staff accounts cannot perform financial operations");
        }
        if (!u.isEmailVerified()) {   // le numéro de téléphone n'est plus vérifié (décision du 10/12/2026)
            throw BusinessException.forbidden("CONTACT_NOT_VERIFIED", "Email must be verified first");
        }
        if (props.risk().requireKycForFinance()) {
            if (!asSupplier && u.getAccountType() == User.AccountType.INDIVIDUAL) {
                boolean hasPhoto = profiles.findByUserId(userId).map(UserProfile::getAvatarKey).isPresent();
                if (!hasPhoto) {
                    throw BusinessException.forbidden("PROFILE_PHOTO_REQUIRED",
                            "A profile photo is required for this operation");
                }
                return u;
            }
            boolean ok = asSupplier ? kyc.isVerifiedAsSupplier(userId) : kyc.isVerified(userId);
            if (!ok) {
                throw BusinessException.forbidden(asSupplier ? "SUPPLIER_KYC_REQUIRED" : "KYC_REQUIRED",
                        "Identity verification is required for this operation");
            }
        }
        return u;
    }
}
