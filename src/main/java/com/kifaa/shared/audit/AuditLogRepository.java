package com.kifaa.shared.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    Page<AuditLog> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<AuditLog> findByActorUserIdOrderByCreatedAtDesc(Long actorUserId, Pageable pageable);

    Page<AuditLog> findByActorUserIdAndActionInOrderByCreatedAtDesc(Long actorUserId, java.util.Collection<String> actions, Pageable pageable);

    Page<AuditLog> findByActorUserIdAndActionNotInOrderByCreatedAtDesc(Long actorUserId, java.util.Collection<String> actions, Pageable pageable);
}
