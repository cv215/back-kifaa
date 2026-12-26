package com.kifaa.delivery.arrival;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface ArrivalRequestRepository extends JpaRepository<ArrivalRequest, Long> {

    Optional<ArrivalRequest> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from ArrivalRequest r where r.tokenHash = :hash")
    Optional<ArrivalRequest> lockByTokenHash(String hash);

    long countByTransactionIdAndCreatedAtAfter(Long transactionId, java.time.Instant after);
}
