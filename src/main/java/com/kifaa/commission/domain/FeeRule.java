package com.kifaa.commission.domain;

import com.kifaa.shared.error.BusinessException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/** Frais de dépôt / retrait par moyen de paiement (CDC §13.3). Aucune valeur par défaut. */
@Entity
@Table(name = "fee_rules")
public class FeeRule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private String operation;

    @Column(nullable = false, updatable = false)
    private String method;

    @Column(name = "rule_version", nullable = false, updatable = false)
    private int ruleVersion;

    @Column(name = "fixed_amount", nullable = false, updatable = false)
    private long fixedAmount;

    @Column(name = "rate_percent", nullable = false, updatable = false)
    private BigDecimal ratePercent;

    @Column(name = "min_amount", updatable = false)
    private Long minAmount;

    @Column(name = "max_amount", updatable = false)
    private Long maxAmount;

    @Column(name = "rounding_mode", updatable = false)
    private String roundingMode;

    @Column(nullable = false)
    private String status;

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

    protected FeeRule() {
    }

    public FeeRule(String operation, String method, int ruleVersion, long fixedAmount, BigDecimal ratePercent,
                   Long minAmount, Long maxAmount, String roundingMode, Long createdBy, Instant now) {
        this.operation = operation;
        this.method = method;
        this.ruleVersion = ruleVersion;
        this.fixedAmount = fixedAmount;
        this.ratePercent = ratePercent;
        this.minAmount = minAmount;
        this.maxAmount = maxAmount;
        this.roundingMode = roundingMode;
        this.status = CommissionRule.Status.PENDING_VALIDATION.name();
        this.createdBy = createdBy;
        this.createdAt = now;
    }

    public long compute(long amount) {
        BigDecimal proportional = BigDecimal.valueOf(amount).multiply(ratePercent).divide(BigDecimal.valueOf(100));
        long prop;
        BigDecimal stripped = proportional.stripTrailingZeros();
        if (stripped.scale() <= 0) {
            prop = stripped.longValueExact();
        } else if (roundingMode == null) {
            throw BusinessException.unprocessable("ROUNDING_RULE_NOT_DEFINED", "Fee is not a whole FCFA amount and no rounding rule is defined");
        } else {
            prop = proportional.setScale(0, RoundingMode.valueOf(roundingMode)).longValueExact();
        }
        long fee = fixedAmount + prop;
        if (minAmount != null) {
            fee = Math.max(fee, minAmount);
        }
        if (maxAmount != null) {
            fee = Math.min(fee, maxAmount);
        }
        return fee;
    }

    public void activate(Long approver, Instant now) {
        this.status = CommissionRule.Status.ACTIVE.name();
        this.approvedBy = approver;
        this.effectiveFrom = now;
        this.effectiveTo = null;
    }

    public void retire(Instant now) {
        this.status = CommissionRule.Status.RETIRED.name();
        this.effectiveTo = now;
    }

    public Long getId() { return id; }
    public String getOperation() { return operation; }
    public String getMethod() { return method; }
    public int getRuleVersion() { return ruleVersion; }
    public long getFixedAmount() { return fixedAmount; }
    public BigDecimal getRatePercent() { return ratePercent; }
    public Long getMinAmount() { return minAmount; }
    public Long getMaxAmount() { return maxAmount; }
    public String getRoundingMode() { return roundingMode; }
    public String getStatus() { return status; }
    public Instant getEffectiveFrom() { return effectiveFrom; }
    public Long getCreatedBy() { return createdBy; }
    public Long getApprovedBy() { return approvedBy; }
}
