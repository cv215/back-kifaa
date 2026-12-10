package com.kifaa.finance.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Version des règles financières. Seul le Super Admin la crée, la modifie (avant approbation), l'approuve, la refuse
 * et l'active. Une version approuvée n'est plus jamais modifiée ; les opérations gardent la version utilisée.
 */
@Entity
@Table(name = "financial_rule_versions")
public class FinancialRuleVersion {

    public enum Status { DRAFT, PENDING_APPROVAL, APPROVED, ACTIVE, REJECTED, SUPERSEDED }

    /** Configuration du transfert effectué par une entreprise (§6 : à définir et valider par le Super Admin). */
    public enum BusinessTransferMode { NOT_SET, DISABLED, RATE }

    public static final Set<String> ROUNDING_MODES = Set.of("HALF_UP", "DOWN", "UP");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, updatable = false)
    private int version;

    @Column(nullable = false)
    private String status;

    @Column(name = "deposit_commission_percent", nullable = false, updatable = false)
    private BigDecimal depositCommissionPercent = FinancialFormulas.DEPOSIT_COMMISSION_PERCENT;

    @Column(name = "withdrawal_deduction_percent", nullable = false, updatable = false)
    private BigDecimal withdrawalDeductionPercent = FinancialFormulas.WITHDRAWAL_DEDUCTION_PERCENT;

    @Column(name = "transfer_commission_percent", nullable = false, updatable = false)
    private BigDecimal transferCommissionPercent = FinancialFormulas.TRANSFER_COMMISSION_PERCENT;

    @Column(name = "transfer_rate_client")
    private BigDecimal transferRateClient;

    @Column(name = "transfer_rate_supplier")
    private BigDecimal transferRateSupplier;

    @Column(name = "business_transfer_mode", nullable = false)
    private String businessTransferMode = BusinessTransferMode.NOT_SET.name();

    @Column(name = "transfer_rate_business")
    private BigDecimal transferRateBusiness;

    @Column(name = "transfer_condition_confirmed", nullable = false)
    private boolean transferConditionConfirmed;

    @Column(name = "rounding_mode")
    private String roundingMode;

    private String notes;

    @Column(name = "previous_version_id")
    private Long previousVersionId;

    @Column(name = "created_by")
    private Long createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "approved_by")
    private Long approvedBy;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "activated_by")
    private Long activatedBy;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "rejected_by")
    private Long rejectedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Column(name = "superseded_at")
    private Instant supersededAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private long rowVersion;

    protected FinancialRuleVersion() {
    }

    /** Nouveau brouillon : reprend les paramètres administrables de {@code base} (s'il y en a une). */
    public static FinancialRuleVersion draftFrom(int version, FinancialRuleVersion base, Long actorId, Instant now) {
        FinancialRuleVersion v = new FinancialRuleVersion();
        v.version = version;
        v.status = Status.DRAFT.name();
        if (base != null) {
            v.transferRateClient = base.transferRateClient;
            v.transferRateSupplier = base.transferRateSupplier;
            v.businessTransferMode = base.businessTransferMode;
            v.transferRateBusiness = base.transferRateBusiness;
            v.transferConditionConfirmed = base.transferConditionConfirmed;
            v.roundingMode = base.roundingMode;
            v.previousVersionId = base.id;
        }
        v.createdBy = actorId;
        v.createdAt = now;
        v.updatedAt = now;
        return v;
    }

    /** Conditions obligatoires non remplies (vide = configuration complète, activable). */
    public List<String> missingRequirements() {
        List<String> m = new ArrayList<>();
        if (!FinancialFormulas.isAllowedTransferRate(transferRateClient)) {
            m.add("TRANSFER_RATE_CLIENT");
        }
        if (!FinancialFormulas.isAllowedTransferRate(transferRateSupplier)) {
            m.add("TRANSFER_RATE_SUPPLIER");
        }
        BusinessTransferMode bm = BusinessTransferMode.valueOf(businessTransferMode);
        if (bm == BusinessTransferMode.NOT_SET
                || (bm == BusinessTransferMode.RATE && !FinancialFormulas.isAllowedTransferRate(transferRateBusiness))) {
            m.add("BUSINESS_TRANSFER");
        }
        if (!transferConditionConfirmed) {
            m.add("TRANSFER_CONDITION_CONFIRMATION");
        }
        if (roundingMode == null || !ROUNDING_MODES.contains(roundingMode)) {
            m.add("ROUNDING_MODE");
        }
        return m;
    }

    public boolean editable() {
        return Status.DRAFT.name().equals(status) || Status.PENDING_APPROVAL.name().equals(status);
    }

    public RoundingMode rounding() {
        return RoundingMode.valueOf(roundingMode);
    }

    public Status statusEnum() {
        return Status.valueOf(status);
    }

    // ---- transitions (contrôlées par FinancialRuleService) ----

    public void setParameters(BigDecimal client, BigDecimal supplier, String businessMode, BigDecimal business,
                              boolean conditionConfirmed, String rounding, String notes, Instant now) {
        this.transferRateClient = client;
        this.transferRateSupplier = supplier;
        this.businessTransferMode = businessMode;
        this.transferRateBusiness = BusinessTransferMode.RATE.name().equals(businessMode) ? business : null;
        this.transferConditionConfirmed = conditionConfirmed;
        this.roundingMode = rounding;
        this.notes = notes;
        this.updatedAt = now;
    }

    public void submit(Instant now) {
        this.status = Status.PENDING_APPROVAL.name();
        this.submittedAt = now;
        this.updatedAt = now;
    }

    public void approve(Long actor, Instant now) {
        this.status = Status.APPROVED.name();
        this.approvedBy = actor;
        this.approvedAt = now;
        this.updatedAt = now;
    }

    public void reject(Long actor, String reason, Instant now) {
        this.status = Status.REJECTED.name();
        this.rejectedBy = actor;
        this.rejectedAt = now;
        this.rejectionReason = reason;
        this.updatedAt = now;
    }

    public void activate(Long actor, Instant now) {
        this.status = Status.ACTIVE.name();
        this.activatedBy = actor;
        this.activatedAt = now;
        this.updatedAt = now;
    }

    public void supersede(Instant now) {
        this.status = Status.SUPERSEDED.name();
        this.supersededAt = now;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public int getVersion() { return version; }
    public String getStatus() { return status; }
    public BigDecimal getDepositCommissionPercent() { return depositCommissionPercent; }
    public BigDecimal getWithdrawalDeductionPercent() { return withdrawalDeductionPercent; }
    public BigDecimal getTransferCommissionPercent() { return transferCommissionPercent; }
    public BigDecimal getTransferRateClient() { return transferRateClient; }
    public BigDecimal getTransferRateSupplier() { return transferRateSupplier; }
    public String getBusinessTransferMode() { return businessTransferMode; }
    public BigDecimal getTransferRateBusiness() { return transferRateBusiness; }
    public boolean isTransferConditionConfirmed() { return transferConditionConfirmed; }
    public String getRoundingMode() { return roundingMode; }
    public String getNotes() { return notes; }
    public Long getPreviousVersionId() { return previousVersionId; }
    public Long getCreatedBy() { return createdBy; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getSubmittedAt() { return submittedAt; }
    public Long getApprovedBy() { return approvedBy; }
    public Instant getApprovedAt() { return approvedAt; }
    public Long getActivatedBy() { return activatedBy; }
    public Instant getActivatedAt() { return activatedAt; }
    public Long getRejectedBy() { return rejectedBy; }
    public Instant getRejectedAt() { return rejectedAt; }
    public String getRejectionReason() { return rejectionReason; }
    public Instant getSupersededAt() { return supersededAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
