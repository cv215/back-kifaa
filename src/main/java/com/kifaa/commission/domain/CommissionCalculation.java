package com.kifaa.commission.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import org.hibernate.annotations.Immutable;

/** Trace immuable d'un calcul : taux, base, montants, parties et version de règle utilisés. */
@Entity
@Immutable
@Table(name = "commission_calculations")
public class CommissionCalculation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(nullable = false)
    private String category;

    @Column(name = "rule_version", nullable = false)
    private int ruleVersion;

    @Column(name = "base_amount", nullable = false)
    private long baseAmount;

    @Column(name = "rate_percent", nullable = false)
    private BigDecimal ratePercent;

    @Column(nullable = false)
    private long total;

    @Column(name = "payer_part", nullable = false)
    private long payerPart;

    @Column(name = "payee_part", nullable = false)
    private long payeePart;

    @Column(name = "subject_type", nullable = false)
    private String subjectType;

    @Column(name = "subject_ref", nullable = false)
    private String subjectRef;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected CommissionCalculation() {
    }

    public CommissionCalculation(CommissionRule rule, CommissionCalculator.CommissionResult r, String subjectType,
                                 String subjectRef, Instant now) {
        this.ruleId = rule.getId();
        this.category = rule.getCategory();
        this.ruleVersion = rule.getRuleVersion();
        this.baseAmount = r.baseAmount();
        this.ratePercent = rule.getRatePercent();
        this.total = r.total();
        this.payerPart = r.payerPart();
        this.payeePart = r.payeePart();
        this.subjectType = subjectType;
        this.subjectRef = subjectRef;
        this.createdAt = now;
    }

    public Long getId() { return id; }
    public long getTotal() { return total; }
}
