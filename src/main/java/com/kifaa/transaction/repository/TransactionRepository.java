package com.kifaa.transaction.repository;

import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    Optional<Transaction> findByReference(String reference);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from Transaction t where t.id = :id")
    Optional<Transaction> lockById(@Param("id") Long id);

    @Query("select t from Transaction t where t.clientUserId = :uid or t.supplierUserId = :uid order by t.createdAt desc")
    Page<Transaction> findForUser(@Param("uid") Long userId, Pageable pageable);

    Page<Transaction> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @Query("select t.id from Transaction t where t.status = :status and t.releaseEligibleAt <= :now")
    List<Long> findReleasable(@Param("status") TransactionStatus status, @Param("now") Instant now);

    long countByStatus(TransactionStatus status);

    /** Transactions encore en cours pour un utilisateur (bloquent la suppression du compte). */
    @Query("select count(t) from Transaction t where (t.clientUserId = :uid or t.supplierUserId = :uid) and t.status in :statuses")
    long countForUserInStatuses(@Param("uid") Long userId, @Param("statuses") java.util.Collection<TransactionStatus> statuses);

    /** Tableau de bord : [createdAt, montant des conditions en vigueur] des transactions créées depuis {@code since}. */
    @Query("select t.createdAt, v.amount from Transaction t, TransactionTermsVersion v "
            + "where v.transactionId = t.id and v.versionNo = t.currentTermsVersion and t.createdAt >= :since")
    List<Object[]> activitySince(@Param("since") Instant since);

    @Query("select coalesce(sum(v.supplierNet), 0) from Transaction t, TransactionTermsVersion v "
            + "where v.transactionId = t.id and v.versionNo = t.currentTermsVersion and t.supplierUserId = :uid "
            + "and t.status = com.kifaa.transaction.domain.TransactionStatus.COMPLETED")
    long completedSalesNet(@Param("uid") Long supplierId);

    @Query("select coalesce(sum(v.supplierNet), 0) from Transaction t, TransactionTermsVersion v "
            + "where v.transactionId = t.id and v.versionNo = t.currentTermsVersion and t.supplierUserId = :uid "
            + "and t.status in (com.kifaa.transaction.domain.TransactionStatus.FUNDED, "
            + "com.kifaa.transaction.domain.TransactionStatus.SHIPPED, com.kifaa.transaction.domain.TransactionStatus.RECEIVED, "
            + "com.kifaa.transaction.domain.TransactionStatus.DISPUTED)")
    long incomingInProgress(@Param("uid") Long supplierId);
}
