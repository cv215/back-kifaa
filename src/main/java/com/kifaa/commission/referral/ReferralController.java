package com.kifaa.commission.referral;

import com.kifaa.identityaccess.repository.UserProfileRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.service.LedgerService;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Parrainage : code personnel et filleuls directs.
 * Le calcul des récompenses n'est PAS actif : niveaux, taux, plafonds et éligibilité restent à valider (D8).
 */
@RestController
@RequestMapping("/api/v1/referrals")
@Tag(name = "Referrals")
public class ReferralController {

    public record Referee(String displayName, Instant joinedAt) {
    }

    public record ReferralView(String referralCode, long directReferrals, List<Referee> referees, long referralBalance,
                               boolean rewardsActive) {
    }

    private final ReferralRelationshipRepository relationships;
    private final UserRepository users;
    private final UserProfileRepository profiles;
    private final LedgerService ledger;

    public ReferralController(ReferralRelationshipRepository relationships, UserRepository users,
                              UserProfileRepository profiles, LedgerService ledger) {
        this.relationships = relationships;
        this.users = users;
        this.profiles = profiles;
        this.ledger = ledger;
    }

    @GetMapping("/me")
    public ReferralView me() {
        Long me = CurrentUser.id();
        var list = relationships.findByReferrerUserIdOrderByCreatedAtDesc(me);
        List<Referee> referees = list.stream().map(r -> new Referee(
                profiles.findByUserId(r.getReferredUserId()).map(p -> p.maskedName()).orElse("?"), r.getCreatedAt())).toList();
        return new ReferralView(users.findById(me).orElseThrow().getReferralCode(), list.size(), referees,
                ledger.userBalance(me, AccountKind.USER_REFERRAL), false);
    }
}
