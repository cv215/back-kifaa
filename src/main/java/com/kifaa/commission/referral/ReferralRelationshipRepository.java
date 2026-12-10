package com.kifaa.commission.referral;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReferralRelationshipRepository extends JpaRepository<ReferralRelationship, Long> {

    List<ReferralRelationship> findByReferrerUserIdOrderByCreatedAtDesc(Long referrerUserId);

    long countByReferrerUserId(Long referrerUserId);
}
