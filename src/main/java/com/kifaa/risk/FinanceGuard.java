package com.kifaa.risk;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserProfile;
import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import org.springframework.stereotype.Component;

/**
 * Contrôles préalables à toute opération financière (CDC §15).
 * La vérification de l'e-mail est exigée par le CDC §5.1. L'exigence de photo de profil est paramétrable (D14) ;
 * la vérification des documents (KYC/KYB) reste possible mais n'est plus exigée pour aucune opération.
 */
@Component
public class FinanceGuard {

    private final UserRepository users;
    private final KifaaProperties props;
    private final UserProfileRepository profiles;

    public FinanceGuard(UserRepository users, KifaaProperties props, UserProfileRepository profiles) {
        this.users = users;
        this.props = props;
        this.profiles = profiles;
    }

    public User requireEligible(Long userId, boolean asSupplier) {
        User u = requireActiveCustomer(userId);
        // Plus aucun dossier de documents exigé (décision du 12/12/2026) : client, fournisseur et entreprise
        // effectuent toutes les opérations dès que leur e-mail est vérifié et leur photo de profil ajoutée.
        // La photo permet à l'autre partie de vérifier à qui elle a affaire avant de payer ou de livrer.
        if (props.risk().requireKycForFinance()
                && profiles.findByUserId(userId).map(UserProfile::getAvatarKey).isEmpty()) {
            throw BusinessException.forbidden("PROFILE_PHOTO_REQUIRED", "A profile photo is required for this operation");
        }
        return u;
    }

    /**
     * Dépôt sur son propre solde (décision du 13/12/2026) : ni documents ni photo de profil exigés ;
     * seuls un compte actif (hors personnel) et une adresse e-mail vérifiée sont nécessaires.
     */
    public User requireEligibleForDeposit(Long userId) {
        return requireActiveCustomer(userId);
    }

    private User requireActiveCustomer(Long userId) {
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
        return u;
    }
}
