package com.kifaa.risk;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.error.BusinessException;
import org.springframework.stereotype.Component;

/**
 * Contrôles préalables à toute opération financière (CDC §15).
 * L'exigence KYC est paramétrable (D14) ; la vérification du téléphone et de l'e-mail est exigée par le CDC §5.1.
 */
@Component
public class FinanceGuard {

    private final UserRepository users;
    private final KycStatusPort kyc;
    private final KifaaProperties props;

    public FinanceGuard(UserRepository users, KycStatusPort kyc, KifaaProperties props) {
        this.users = users;
        this.kyc = kyc;
        this.props = props;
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
            boolean ok = asSupplier ? kyc.isVerifiedAsSupplier(userId) : kyc.isVerified(userId);
            if (!ok) {
                throw BusinessException.forbidden(asSupplier ? "SUPPLIER_KYC_REQUIRED" : "KYC_REQUIRED",
                        "Identity verification is required for this operation");
            }
        }
        return u;
    }
}
