package com.kifaa.transaction.repository;

import com.kifaa.transaction.domain.TransactionStatusHistory;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransactionStatusHistoryRepository extends JpaRepository<TransactionStatusHistory, Long> {

    List<TransactionStatusHistory> findByTransactionIdOrderByCreatedAtAsc(Long transactionId);
}
