package com.kifaa.commission.repository;

import com.kifaa.commission.domain.CommissionCalculation;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CommissionCalculationRepository extends JpaRepository<CommissionCalculation, Long> {
}
