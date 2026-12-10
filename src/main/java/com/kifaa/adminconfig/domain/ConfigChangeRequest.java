package com.kifaa.adminconfig.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;

/** Demande de changement sensible soumise à double approbation (« quatre yeux »). */
@Entity
@Table(name = "config_change_requests")
public class ConfigChangeRequest {

    public enum Status { PENDING, APPROVED, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "change_type", nullable = false, updatable = false)
    private String changeType;

    @Column(name = "target_id", nullable = false, updatable = false)
    private Long targetId;

    @Column(nullable = false, updatable = false)
    private String summary;

    @Column(nullable = false)
    private String status;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private Long requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "decided_by")
    private Long decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_comment")
    private String decisionComment;

    @Version
    private long version;

    protected ConfigChangeRequest() {
    }

    public ConfigChangeRequest(String changeType, Long targetId, String summary, Long requestedBy, Instant now) {
        this.changeType = changeType;
        this.targetId = targetId;
        this.summary = summary;
        this.requestedBy = requestedBy;
        this.requestedAt = now;
        this.status = Status.PENDING.name();
    }

    /** Demande devenue sans objet : la règle a été activée ou désactivée directement par le super administrateur. */
    public void supersede(Long actor, String comment, Instant now) {
        if (!Status.PENDING.name().equals(status)) {
            return;
        }
        this.status = Status.REJECTED.name();
        this.decidedBy = actor;
        this.decidedAt = now;
        this.decisionComment = comment;
    }

    public void decide(boolean approve, Long decider, String comment, Instant now) {
        if (!Status.PENDING.name().equals(status)) {
            throw new IllegalStateException("Already decided");
        }
        if (decider.equals(requestedBy)) {
            throw new IllegalStateException("Separation of duties: requester cannot decide");
        }
        this.status = approve ? Status.APPROVED.name() : Status.REJECTED.name();
        this.decidedBy = decider;
        this.decidedAt = now;
        this.decisionComment = comment;
    }

    public Long getId() { return id; }
    public String getChangeType() { return changeType; }
    public Long getTargetId() { return targetId; }
    public String getSummary() { return summary; }
    public String getStatus() { return status; }
    public Long getRequestedBy() { return requestedBy; }
    public Instant getRequestedAt() { return requestedAt; }
    public Long getDecidedBy() { return decidedBy; }
    public Instant getDecidedAt() { return decidedAt; }
    public String getDecisionComment() { return decisionComment; }
}
