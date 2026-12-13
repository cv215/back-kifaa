package com.kifaa.risk;

import com.kifaa.identityaccess.service.KycStatusPort;
import com.kifaa.shared.config.KifaaProperties;
import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Tarif « documents non validés » (décision du 13/12/2026) : tant que ses documents ne sont pas validés, un utilisateur
 * paie 5 % sur ses transferts et 5 % pour sa part d'un achat ou d'une vente sécurisée. Le dépôt reste gratuit.
 * Dès qu'un dossier est validé, les taux normaux s'appliquent aux nouvelles opérations (le taux d'une transaction est
 * figé à la création ou à la proposition de ses conditions).
 */
@Component
public class UnverifiedPricing {

    private final KycStatusPort kyc;
    private final KifaaProperties props;

    public UnverifiedPricing(KycStatusPort kyc, KifaaProperties props) {
        this.kyc = kyc;
        this.props = props;
    }

    /** Taux minimal imposé à cet utilisateur, ou vide s'il est vérifié (ou si le tarif est désactivé). */
    public Optional<BigDecimal> rateFor(Long userId) {
        BigDecimal r = props.risk() == null ? null : props.risk().unverifiedRatePercent();
        if (r == null || r.signum() <= 0 || kyc.isVerified(userId)) {
            return Optional.empty();
        }
        return Optional.of(r);
    }
}
