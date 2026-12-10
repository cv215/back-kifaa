package com.kifaa.shared.audit;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Journalisation des actions sensibles (append-only, protégé par trigger SQL). */
@Service
public class AuditService {

    private final AuditLogRepository repository;
    private final Clock clock;

    public AuditService(AuditLogRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void log(Long actorUserId, String action, String entityType, Object entityId, String details) {
        repository.save(new AuditLog(actorUserId, action, entityType, entityId == null ? null : String.valueOf(entityId),
                details, currentIp(), Instant.now(clock)));
    }

    /** Pour les événements hors transaction métier (ex. échec de connexion). */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void logIndependent(Long actorUserId, String action, String entityType, Object entityId, String details) {
        repository.save(new AuditLog(actorUserId, action, entityType, entityId == null ? null : String.valueOf(entityId),
                details, currentIp(), Instant.now(clock)));
    }

    /** Ce qu'a fait une personne : actions (« actions »), pages consultées (« views ») ou tout. */
    @Transactional(readOnly = true)
    public Page<AuditLog> byActor(Long actorId, String filter, Pageable pageable) {
        java.util.List<String> views = java.util.List.of("STAFF_VIEW");
        if ("views".equals(filter)) {
            return repository.findByActorUserIdAndActionInOrderByCreatedAtDesc(actorId, views, pageable);
        }
        if ("actions".equals(filter)) {
            return repository.findByActorUserIdAndActionNotInOrderByCreatedAtDesc(actorId, views, pageable);
        }
        return repository.findByActorUserIdOrderByCreatedAtDesc(actorId, pageable);
    }

    @Transactional(readOnly = true)
    public Page<AuditLog> list(Pageable pageable) {
        return repository.findAllByOrderByCreatedAtDesc(pageable);
    }

    public static String currentIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            HttpServletRequest req = attrs.getRequest();
            return req.getRemoteAddr();
        }
        return null;
    }
}
