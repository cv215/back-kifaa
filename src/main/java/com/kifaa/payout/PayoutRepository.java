package com.kifaa.payout;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PayoutRepository extends JpaRepository<Payout, Long> {

    Optional<Payout> findByUserIdAndIdempotencyKey(Long userId, String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payout p where p.providerReference = :ref")
    Optional<Payout> lockByProviderReference(@Param("ref") String ref);

    Optional<Payout> findByReference(String reference);

    Page<Payout> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    /** Retraits transmis à l'agrégateur réel (hors simulation SBXP-) et toujours sans réponse, à revérifier. */
    @Query("select p from Payout p where p.status = 'SENT' and p.providerReference is not null"
            + " and p.providerReference not like 'SBXP-%' and p.createdAt between :from and :to order by p.createdAt asc")
    java.util.List<Payout> sentAwaitingProvider(@Param("from") java.time.Instant from, @Param("to") java.time.Instant to,
                                                Pageable page);
}
