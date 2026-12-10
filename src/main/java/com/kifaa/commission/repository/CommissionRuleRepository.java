package com.kifaa.commission.repository;

import com.kifaa.commission.domain.CommissionRule;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CommissionRuleRepository extends JpaRepository<CommissionRule, Long> {

    Optional<CommissionRule> findFirstByCategoryAndStatus(String category, String status);

    List<CommissionRule> findAllByOrderByCategoryAscRuleVersionDesc();

    @Query("select coalesce(max(r.ruleVersion), 0) from CommissionRule r where r.category = :category")
    int maxVersion(@Param("category") String category);
}
