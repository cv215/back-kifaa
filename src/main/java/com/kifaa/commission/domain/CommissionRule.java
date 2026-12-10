package com.kifaa.commission.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/** Règle de commission versionnée. Une règle ACTIVE n'est jamais modifiée : on crée une nouvelle version. */
@Entity
@Table(name = "commission_rules")
public class CommissionRule {

    public enum Status { PENDING_VALIDATION, ACTIVE, RETIRED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String category;

    @Column(name = "label_fr", nullable = false, updatable = false)
    private String labelFr;

    @Column(name = "label_en", nullable = false, updatable = false)
    private String labelEn;

    @Column(name = "rule_version", nullable = false, updatable = false)
    private int ruleVersion;

    @Column(name = "rate_percent", nullable = false, updatable = false)
    private BigDecimal ratePercent;

    @Column(name = "payer_share_pct", updatable = false)
    private BigDecimal payerSharePct;

    @Column(name = "payee_share_pct", updatable = false)
    private BigDecimal payeeSharePct;

    @Column(name = "rounding_mode", updatable = false)
    private String roundingMode;

    @Column(nullable = false)
    private String status;

    private String note;

    @Column(name = "effective_from")
    private Instant effectiveFrom;

    @Column(name = "effective_to")
    private Instant effectiveTo;

    @Column(name = "created_by", updatable = false)
    private Long createdBy;

    @Column(name = "approved_by")
    private Long approvedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected CommissionRule() {
    }

    public CommissionRule(String category, String labelFr, String labelEn, int ruleVersion, BigDecimal ratePercent,
                          BigDecimal payerSharePct, BigDecimal payeeSharePct, String roundingMode, String note,
                          Long createdBy, Instant now) {
        this.category = category;
        this.labelFr = labelFr;
        this.labelEn = labelEn;
        this.ruleVersion = ruleVersion;
        this.ratePercent = ratePercent;
        this.payerSharePct = payerSharePct;
        this.payeeSharePct = payeeSharePct;
        this.roundingMode = roundingMode;
        this.note = note;
        this.status = Status.PENDING_VALIDATION.name();
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public void activate(Long approver, Instant now) {
        this.status = Status.ACTIVE.name();
        this.approvedBy = approver;
        this.effectiveFrom = now;
        this.effectiveTo = null;
    }

    public void retire(Instant now) {
        this.status = Status.RETIRED.name();
        this.effectiveTo = now;
    }

    public boolean isActive() {
        return Status.ACTIVE.name().equals(status);
    }

    public CommissionCalculator.RuleSnapshot snapshot() {
        return new CommissionCalculator.RuleSnapshot(isActive(), ratePercent, payerSharePct, payeeSharePct,
                roundingMode == null ? null : RoundingMode.valueOf(roundingMode));
    }

    public Long getId() { return id; }
    public String getCategory() { return category; }
    public String getLabelFr() { return labelFr; }
    public String getLabelEn() { return labelEn; }
    public int getRuleVersion() { return ruleVersion; }
    public BigDecimal getRatePercent() { return ratePercent; }
    public BigDecimal getPayerSharePct() { return payerSharePct; }
    public BigDecimal getPayeeSharePct() { return payeeSharePct; }
    public String getRoundingMode() { return roundingMode; }
    public String getStatus() { return status; }
    public String getNote() { return note; }
    public Instant getEffectiveFrom() { return effectiveFrom; }
    public Instant getEffectiveTo() { return effectiveTo; }
    public Long getCreatedBy() { return createdBy; }
    public Long getApprovedBy() { return approvedBy; }
}
