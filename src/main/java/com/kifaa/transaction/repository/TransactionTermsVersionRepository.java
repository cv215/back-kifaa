package com.kifaa.transaction.repository;

import com.kifaa.transaction.domain.TransactionTermsVersion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransactionTermsVersionRepository extends JpaRepository<TransactionTermsVersion, Long> {

    Optional<TransactionTermsVersion> findByTransactionIdAndVersionNo(Long transactionId, int versionNo);

    List<TransactionTermsVersion> findByTransactionIdOrderByVersionNoAsc(Long transactionId);
}
