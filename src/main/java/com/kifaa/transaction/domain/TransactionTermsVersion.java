package com.kifaa.transaction.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Version des conditions d'une transaction. Toute modification crée une nouvelle version qui doit être
 * acceptée par les deux parties : aucune modification silencieuse possible (CDC §29).
 * La commission est figée dans la version (taux, version de règle, montants).
 */
@Entity
@Table(name = "transaction_terms_versions")
public class TransactionTermsVersion {

    public enum DeliveryMode {
        SUPPLIER_DELIVERY, HAND_DELIVERY, PARTNER_COURIER,
        /** Expédition (transporteur, gare routière…) : reçu d'expédition + photo du colis exigés. */
        SHIPPING,
        /** Importation : comme l'expédition, puis message « colis arrivé » avec photo lisible du colis. */
        IMPORT;

        /** Modes où l'expédition doit être prouvée (reçu + colis) avant d'être confirmée. */
        public boolean requiresShippingProof() { return this == SHIPPING || this == IMPORT; }

        /** Modes où le fournisseur remet lui-même le colis au client. */
        public boolean handDelivered() { return this == SUPPLIER_DELIVERY || this == HAND_DELIVERY; }
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "version_no", nullable = false, updatable = false)
    private int versionNo;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, updatable = false)
    private String description;

    @Column(name = "delivery_mode", nullable = false, updatable = false)
    private String deliveryMode;

    @Column(name = "shipping_delay_days", nullable = false, updatable = false)
    private int shippingDelayDays;

    @Column(name = "proposed_by_user_id", nullable = false, updatable = false)
    private Long proposedByUserId;

    @Column(name = "client_accepted_at")
    private Instant clientAcceptedAt;

    @Column(name = "supplier_accepted_at")
    private Instant supplierAcceptedAt;

    @Column(name = "commission_rule_id", nullable = false, updatable = false)
    private Long commissionRuleId;

    @Column(name = "commission_category", nullable = false, updatable = false)
    private String commissionCategory;

    @Column(name = "commission_rule_version", nullable = false, updatable = false)
    private int commissionRuleVersion;

    @Column(name = "commission_rate", nullable = false, updatable = false)
    private BigDecimal commissionRate;

    @Column(name = "commission_total", nullable = false, updatable = false)
    private long commissionTotal;

    @Column(name = "client_fee", nullable = false, updatable = false)
    private long clientFee;

    @Column(name = "supplier_fee", nullable = false, updatable = false)
    private long supplierFee;

    @Column(name = "client_total", nullable = false, updatable = false)
    private long clientTotal;

    @Column(name = "supplier_net", nullable = false, updatable = false)
    private long supplierNet;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected TransactionTermsVersion() {
    }

    public TransactionTermsVersion(Long transactionId, int versionNo, long amount, String description,
                                   DeliveryMode deliveryMode, int shippingDelayDays, Long proposedByUserId,
                                   Long commissionRuleId, String commissionCategory, int commissionRuleVersion,
                                   BigDecimal commissionRate, long commissionTotal, long clientFee, long supplierFee,
                                   long clientTotal, long supplierNet, Instant now) {
        this.transactionId = transactionId;
        this.versionNo = versionNo;
        this.amount = amount;
        this.description = description;
        this.deliveryMode = deliveryMode.name();
        this.shippingDelayDays = shippingDelayDays;
        this.proposedByUserId = proposedByUserId;
        this.commissionRuleId = commissionRuleId;
        this.commissionCategory = commissionCategory;
        this.commissionRuleVersion = commissionRuleVersion;
        this.commissionRate = commissionRate;
        this.commissionTotal = commissionTotal;
        this.clientFee = clientFee;
        this.supplierFee = supplierFee;
        this.clientTotal = clientTotal;
        this.supplierNet = supplierNet;
        this.createdAt = now;
    }

    public void acceptAsClient(Instant now) {
        if (clientAcceptedAt == null) {
            clientAcceptedAt = now;
        }
    }

    public void acceptAsSupplier(Instant now) {
        if (supplierAcceptedAt == null) {
            supplierAcceptedAt = now;
        }
    }

    public boolean acceptedByBoth() {
        return clientAcceptedAt != null && supplierAcceptedAt != null;
    }

    public Long getId() { return id; }
    public Long getTransactionId() { return transactionId; }
    public int getVersionNo() { return versionNo; }
    public long getAmount() { return amount; }
    public String getDescription() { return description; }
    public String getDeliveryMode() { return deliveryMode; }
    public int getShippingDelayDays() { return shippingDelayDays; }
    public Long getProposedByUserId() { return proposedByUserId; }
    public Instant getClientAcceptedAt() { return clientAcceptedAt; }
    public Instant getSupplierAcceptedAt() { return supplierAcceptedAt; }
    public Long getCommissionRuleId() { return commissionRuleId; }
    public String getCommissionCategory() { return commissionCategory; }
    public int getCommissionRuleVersion() { return commissionRuleVersion; }
    public BigDecimal getCommissionRate() { return commissionRate; }
    public long getCommissionTotal() { return commissionTotal; }
    public long getClientFee() { return clientFee; }
    public long getSupplierFee() { return supplierFee; }
    public long getClientTotal() { return clientTotal; }
    public long getSupplierNet() { return supplierNet; }
    public Instant getCreatedAt() { return createdAt; }
}
