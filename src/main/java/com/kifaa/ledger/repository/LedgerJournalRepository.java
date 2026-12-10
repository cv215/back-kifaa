package com.kifaa.ledger.repository;

import com.kifaa.ledger.domain.LedgerJournal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerJournalRepository extends JpaRepository<LedgerJournal, Long> {

    Optional<LedgerJournal> findByIdempotencyKey(String idempotencyKey);

    List<LedgerJournal> findByIdIn(Collection<Long> ids);

    List<LedgerJournal> findByRelatedTransactionIdOrderByCreatedAtAsc(Long transactionId);
}
