-- KIFAA V2 : vérification d'identité (KYC) et d'entreprise (KYB)

CREATE TABLE business_profiles (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id                 BIGINT       NOT NULL,
    company_name            VARCHAR(200) NOT NULL,
    rccm_number             VARCHAR(100) NULL,
    tax_id                  VARCHAR(100) NULL,
    beneficial_owners_info  TEXT         NULL,
    created_at              DATETIME(6)  NOT NULL,
    updated_at              DATETIME(6)  NOT NULL,
    CONSTRAINT uk_business_user UNIQUE (user_id),
    CONSTRAINT fk_business_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE identity_verifications (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id           BIGINT       NOT NULL,
    profile_type      VARCHAR(20)  NOT NULL,   -- CLIENT / SUPPLIER / BUSINESS
    status            VARCHAR(20)  NOT NULL,   -- DRAFT / PENDING / VERIFIED / REJECTED
    rejection_reason  VARCHAR(500) NULL,
    reviewer_user_id  BIGINT       NULL,
    submitted_at      DATETIME(6)  NULL,
    reviewed_at       DATETIME(6)  NULL,
    created_at        DATETIME(6)  NOT NULL,
    updated_at        DATETIME(6)  NOT NULL,
    version           BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT fk_kyc_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_kyc_reviewer FOREIGN KEY (reviewer_user_id) REFERENCES users (id),
    INDEX idx_kyc_status (status, submitted_at),
    INDEX idx_kyc_user (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Couvre IdentityDocument et BusinessDocument (champ document_type)
CREATE TABLE identity_documents (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    verification_id    BIGINT       NOT NULL,
    user_id            BIGINT       NOT NULL,
    document_type      VARCHAR(40)  NOT NULL,
    storage_key        VARCHAR(255) NOT NULL,
    original_filename  VARCHAR(255) NULL,
    content_type       VARCHAR(100) NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    sha256             CHAR(64)     NOT NULL,
    created_at         DATETIME(6)  NOT NULL,
    CONSTRAINT uk_doc_storage UNIQUE (storage_key),
    CONSTRAINT fk_doc_verif FOREIGN KEY (verification_id) REFERENCES identity_verifications (id),
    CONSTRAINT fk_doc_user FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX idx_doc_verif (verification_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
