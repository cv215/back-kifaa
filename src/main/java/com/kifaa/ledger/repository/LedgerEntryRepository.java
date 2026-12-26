package com.kifaa.ledger.repository;

import com.kifaa.ledger.domain.LedgerEntry;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

    @Query("select coalesce(sum(e.amount), 0) from LedgerEntry e where e.accountId = :accountId and e.direction = :direction")
    long sumByDirection(@Param("accountId") Long accountId, @Param("direction") String direction);

    Page<LedgerEntry> findByAccountIdInOrderByIdDesc(Collection<Long> accountIds, Pageable pageable);

    List<LedgerEntry> findByJournalId(Long journalId);

    /** Contrôle global : tous journaux confondus, total débits - total crédits doit valoir 0. */
    @Query("select coalesce(sum(case when e.direction = 'DEBIT' then e.amount else -e.amount end), 0) from LedgerEntry e")
    long globalImbalance();

    /** Crédits moins débits de tous les comptes d'un type, dans un environnement (LIVE / SANDBOX). */
    @Query("select coalesce(sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end), 0)"
            + " from LedgerEntry e, com.kifaa.ledger.domain.LedgerAccount a"
            + " where e.accountId = a.id and a.accountKind = :kind and a.environment = :env")
    long creditMinusDebitByKind(@Param("kind") com.kifaa.ledger.domain.AccountKind kind, @Param("env") String env);

    /** Idem, limité aux écritures passées depuis {@code since}. */
    @Query("select coalesce(sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end), 0)"
            + " from LedgerEntry e, com.kifaa.ledger.domain.LedgerAccount a"
            + " where e.accountId = a.id and a.accountKind = :kind and a.environment = :env and e.createdAt >= :since")
    long creditMinusDebitByKindSince(@Param("kind") com.kifaa.ledger.domain.AccountKind kind, @Param("env") String env,
                                     @Param("since") java.time.Instant since);
}
