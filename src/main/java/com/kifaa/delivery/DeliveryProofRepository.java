package com.kifaa.delivery;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeliveryProofRepository extends JpaRepository<DeliveryProof, Long> {

    List<DeliveryProof> findByTransactionIdOrderByIdAsc(Long transactionId);

    boolean existsByTransactionIdAndKind(Long transactionId, String kind);

    long countByTransactionId(Long transactionId);
}
