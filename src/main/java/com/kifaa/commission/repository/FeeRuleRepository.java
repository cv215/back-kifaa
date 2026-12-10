package com.kifaa.commission.repository;

import com.kifaa.commission.domain.FeeRule;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface FeeRuleRepository extends JpaRepository<FeeRule, Long> {

    Optional<FeeRule> findFirstByOperationAndMethodAndStatus(String operation, String method, String status);

    List<FeeRule> findAllByOrderByOperationAscMethodAscRuleVersionDesc();

    @Query("select coalesce(max(r.ruleVersion), 0) from FeeRule r where r.operation = :op and r.method = :method")
    int maxVersion(@Param("op") String operation, @Param("method") String method);
}
