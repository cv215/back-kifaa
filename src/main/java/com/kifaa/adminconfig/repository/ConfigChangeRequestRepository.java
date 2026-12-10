package com.kifaa.adminconfig.repository;

import com.kifaa.adminconfig.domain.ConfigChangeRequest;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConfigChangeRequestRepository extends JpaRepository<ConfigChangeRequest, Long> {

    List<ConfigChangeRequest> findTop100ByOrderByRequestedAtDesc();

    boolean existsByChangeTypeAndTargetIdAndStatus(String changeType, Long targetId, String status);

    long countByStatus(String status);

    List<ConfigChangeRequest> findByChangeTypeAndTargetIdAndStatus(String changeType, Long targetId, String status);
}
