package com.kifaa.payout;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PayoutDestinationRepository extends JpaRepository<PayoutDestination, Long> {

    List<PayoutDestination> findByUserIdAndDisabledAtIsNullOrderByCreatedAtDesc(Long userId);
}
