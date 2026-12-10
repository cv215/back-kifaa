package com.kifaa.kyc.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;

@Entity
@Table(name = "business_profiles")
public class BusinessProfile {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "company_name", nullable = false)
    private String companyName;

    @Column(name = "rccm_number")
    private String rccmNumber;

    @Column(name = "tax_id")
    private String taxId;

    @Column(name = "beneficial_owners_info")
    private String beneficialOwnersInfo;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected BusinessProfile() {
    }

    public BusinessProfile(Long userId, String companyName, Instant now) {
        this.userId = userId;
        this.companyName = companyName;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public void updateLegalInfo(String rccmNumber, String taxId, String beneficialOwnersInfo, Instant now) {
        this.rccmNumber = rccmNumber;
        this.taxId = taxId;
        this.beneficialOwnersInfo = beneficialOwnersInfo;
        this.updatedAt = now;
    }

    public Long getId() { return id; }
    public Long getUserId() { return userId; }
    public String getCompanyName() { return companyName; }

    public void anonymize() { this.companyName = "Entreprise supprimée"; }
    public String getRccmNumber() { return rccmNumber; }
    public String getTaxId() { return taxId; }
    public String getBeneficialOwnersInfo() { return beneficialOwnersInfo; }
}
