package com.kifaa.delivery;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface HandoverOtpRepository extends JpaRepository<HandoverOtp, Long> {

    Optional<HandoverOtp> findFirstByTransactionIdAndConsumedAtIsNullOrderByCreatedAtDesc(Long transactionId);
}
