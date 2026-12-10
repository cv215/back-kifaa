package com.kifaa.kyc.repository;

import com.kifaa.kyc.domain.IdentityVerification;
import com.kifaa.kyc.domain.IdentityVerification.Status;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IdentityVerificationRepository extends JpaRepository<IdentityVerification, Long> {

    Optional<IdentityVerification> findFirstByUserIdOrderByCreatedAtDesc(Long userId);

    boolean existsByUserIdAndStatus(Long userId, Status status);

    boolean existsByUserIdAndStatusAndProfileTypeIn(Long userId, Status status,
                                                    java.util.Collection<IdentityVerification.ProfileType> types);

    Page<IdentityVerification> findByStatusOrderBySubmittedAtAsc(Status status, Pageable pageable);

    long countByStatus(Status status);
}
