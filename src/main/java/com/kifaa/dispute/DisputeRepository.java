package com.kifaa.dispute;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DisputeRepository extends JpaRepository<Dispute, Long> {

    boolean existsByTransactionIdAndStatus(Long transactionId, String status);

    Optional<Dispute> findFirstByTransactionIdAndStatus(Long transactionId, String status);

    List<Dispute> findByTransactionIdOrderByCreatedAtAsc(Long transactionId);

    Page<Dispute> findByStatusOrderByCreatedAtAsc(String status, Pageable pageable);

    long countByStatus(String status);
}
