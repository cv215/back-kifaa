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
}
