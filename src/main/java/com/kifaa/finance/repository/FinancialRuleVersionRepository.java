package com.kifaa.finance.repository;

import com.kifaa.finance.domain.FinancialRuleVersion;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface FinancialRuleVersionRepository extends JpaRepository<FinancialRuleVersion, Long> {

    Optional<FinancialRuleVersion> findFirstByStatus(String status);

    List<FinancialRuleVersion> findAllByOrderByVersionDesc();

    @Query("select coalesce(max(v.version), 0) from FinancialRuleVersion v")
    int maxVersion();
}
