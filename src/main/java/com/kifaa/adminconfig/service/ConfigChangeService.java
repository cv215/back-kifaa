package com.kifaa.adminconfig.service;

import com.kifaa.adminconfig.domain.ConfigChangeRequest;
import com.kifaa.adminconfig.repository.ConfigChangeRequestRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConfigChangeService {

    private final ConfigChangeRequestRepository repository;
    private final Map<String, ConfigChangeHandler> handlers;
    private final AuditService audit;
    private final Clock clock;

    public ConfigChangeService(ConfigChangeRequestRepository repository, List<ConfigChangeHandler> handlers,
                               AuditService audit, Clock clock) {
        this.repository = repository;
        this.handlers = handlers.stream().collect(Collectors.toMap(ConfigChangeHandler::changeType, Function.identity()));
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional
    public ConfigChangeRequest request(String changeType, Long targetId, Long requesterId) {
        ConfigChangeHandler h = handler(changeType);
        if (repository.existsByChangeTypeAndTargetIdAndStatus(changeType, targetId, ConfigChangeRequest.Status.PENDING.name())) {
            throw BusinessException.conflict("CHANGE_ALREADY_PENDING", "A request is already pending for this item");
        }
        ConfigChangeRequest r = repository.save(new ConfigChangeRequest(changeType, targetId, h.describe(targetId),
                requesterId, Instant.now(clock)));
        audit.log(requesterId, "CONFIG_CHANGE_REQUESTED", "ConfigChangeRequest", r.getId(), r.getSummary());
        return r;
    }

    @Transactional
    public ConfigChangeRequest decide(Long requestId, boolean approve, String comment, Long deciderId) {
        ConfigChangeRequest r = repository.findById(requestId)
                .orElseThrow(() -> BusinessException.notFound("CHANGE_NOT_FOUND", "Not found"));
        try {
            r.decide(approve, deciderId, comment, Instant.now(clock));
        } catch (IllegalStateException e) {
            String code = e.getMessage().startsWith("Separation") ? "SEPARATION_OF_DUTIES" : "CHANGE_ALREADY_DECIDED";
            throw BusinessException.forbidden(code, e.getMessage());
        }
        if (approve) {
            handler(r.getChangeType()).apply(r.getTargetId(), deciderId);
        }
        audit.log(deciderId, approve ? "CONFIG_CHANGE_APPROVED" : "CONFIG_CHANGE_REJECTED", "ConfigChangeRequest",
                r.getId(), r.getSummary() + (comment == null ? "" : " / " + comment));
        return r;
    }

    /**
     * Action directe du super administrateur (sans seconde approbation) : la règle est activée ou réactivée immédiatement.
     * Les demandes en attente pour la même règle sont closes. Tout est tracé dans le journal d'audit.
     */
    @Transactional
    public String activateNow(String changeType, Long targetId, Long actorId) {
        String summary = handler(changeType).activateNow(targetId, actorId);
        closePending(changeType, targetId, actorId, "Activée directement par le super administrateur");
        audit.log(actorId, "CONFIG_RULE_ACTIVATED_DIRECTLY", changeType, targetId, summary);
        return summary;
    }

    @Transactional
    public String deactivate(String changeType, Long targetId, Long actorId) {
        String summary = handler(changeType).deactivate(targetId, actorId);
        closePending(changeType, targetId, actorId, "Bloquée par le super administrateur");
        audit.log(actorId, "CONFIG_RULE_DEACTIVATED", changeType, targetId, summary);
        return summary;
    }

    /** Suppression définitive d'une règle jamais utilisée (les demandes en attente la concernant sont closes, tout est tracé). */
    @Transactional
    public String delete(String changeType, Long targetId, Long actorId) {
        closePending(changeType, targetId, actorId, "Règle supprimée par le super administrateur");
        String summary = handler(changeType).delete(targetId, actorId);
        audit.log(actorId, "CONFIG_RULE_DELETED", changeType, targetId, summary);
        return summary;
    }

    private void closePending(String changeType, Long targetId, Long actorId, String comment) {
        Instant now = Instant.now(clock);
        repository.findByChangeTypeAndTargetIdAndStatus(changeType, targetId, ConfigChangeRequest.Status.PENDING.name())
                .forEach(r -> r.supersede(actorId, comment, now));
    }

    @Transactional(readOnly = true)
    public List<ConfigChangeRequest> recent() {
        return repository.findTop100ByOrderByRequestedAtDesc();
    }

    public long countPending() {
        return repository.countByStatus(ConfigChangeRequest.Status.PENDING.name());
    }

    private ConfigChangeHandler handler(String type) {
        ConfigChangeHandler h = handlers.get(type);
        if (h == null) {
            throw BusinessException.badRequest("UNKNOWN_CHANGE_TYPE", "Unknown change type");
        }
        return h;
    }
}
