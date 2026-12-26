package com.kifaa.payment.repository;

import com.kifaa.payment.domain.Payment;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    Optional<Payment> findByUserIdAndIdempotencyKey(Long userId, String key);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.providerCode = :provider and p.providerReference = :ref")
    Optional<Payment> lockByProviderReference(@Param("provider") String provider, @Param("ref") String ref);

    Optional<Payment> findByReference(String reference);

    /** Dépôt identique (même montant, même moyen) encore en attente : une seconde demande le réutilise. */
    @Query("select p from Payment p where p.userId = :user and p.purpose = 'DEPOSIT' and p.status = 'PENDING'"
            + " and p.amount = :amount and p.method = :method and p.createdAt >= :since order by p.createdAt desc")
    List<Payment> recentPendingDeposits(@Param("user") Long user, @Param("amount") long amount, @Param("method") String method,
                                        @Param("since") java.time.Instant since);

    boolean existsByProviderCodeAndProviderReference(String providerCode, String providerReference);

    /** Paiements non confirmés d'un prestataire créés dans une fenêtre : candidats à un rattachement. */
    @Query("select p from Payment p where p.providerCode = :provider and p.status <> 'CONFIRMED'"
            + " and p.createdAt between :from and :to order by p.createdAt desc")
    List<Payment> unconfirmedBetween(@Param("provider") String provider, @Param("from") java.time.Instant from,
                                     @Param("to") java.time.Instant to);

    List<Payment> findByStatusAndCreatedAtAfterOrderByCreatedAtDesc(String status, java.time.Instant after);

    Page<Payment> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    List<Payment> findByStatusInOrderByCreatedAtAsc(List<String> statuses);

    List<Payment> findByTransactionIdOrderByCreatedAtDesc(Long transactionId);

    /** Paiements en attente chez un prestataire, à revérifier (les plus anciens d'abord). */
    @Query("select p from Payment p where p.providerCode = :provider and p.status = 'PENDING' and p.providerReference is not null"
            + " and p.createdAt between :from and :to order by p.createdAt asc")
    List<Payment> pendingAtProvider(@Param("provider") String provider, @Param("from") java.time.Instant from,
                                    @Param("to") java.time.Instant to, Pageable page);

    /**
     * Paiements classés FAILED ou UNKNOWN récemment : SasPay peut confirmer après coup (le client valide tard, l'opérateur
     * répond après le délai). Les plus récents d'abord.
     */
    @Query("select p from Payment p where p.providerCode = :provider and p.status in ('FAILED','UNKNOWN')"
            + " and p.providerReference is not null and p.createdAt between :from and :to order by p.createdAt desc")
    List<Payment> settledButRecheckable(@Param("provider") String provider, @Param("from") java.time.Instant from,
                                        @Param("to") java.time.Instant to, Pageable page);
}
