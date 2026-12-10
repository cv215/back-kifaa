-- KIFAA V4 : grand livre en partie double, paiements, retraits, transferts, commissions, frais
-- Montants en FCFA entiers (BIGINT) : le FCFA n'a pas de subdivision utilisée.

CREATE TABLE ledger_accounts (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    code            VARCHAR(80) NOT NULL,
    owner_user_id   BIGINT      NULL,
    account_kind    VARCHAR(30) NOT NULL,   -- USER_AVAILABLE, USER_BLOCKED, USER_PENDING_PAYOUT, USER_REFERRAL, PLATFORM_COMMISSION, PROVIDER_CLEARING
    normal_side     VARCHAR(6)  NOT NULL,   -- DEBIT (actif) / CREDIT (passif, produit)
    currency        CHAR(3)     NOT NULL DEFAULT 'XAF',
    environment     VARCHAR(10) NOT NULL,   -- LIVE / SANDBOX
    created_at      DATETIME(6) NOT NULL,
    version         BIGINT      NOT NULL DEFAULT 0,
    CONSTRAINT uk_la_code UNIQUE (code),
    CONSTRAINT uk_la_owner_kind UNIQUE (owner_user_id, account_kind, environment),
    CONSTRAINT fk_la_owner FOREIGN KEY (owner_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ledger_journals (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference               VARCHAR(40)  NOT NULL,
    idempotency_key         VARCHAR(120) NOT NULL,
    journal_type            VARCHAR(40)  NOT NULL,
    environment             VARCHAR(10)  NOT NULL,
    related_transaction_id  BIGINT       NULL,
    related_reference       VARCHAR(40)  NULL,
    description             VARCHAR(500) NULL,
    reverses_journal_id     BIGINT       NULL,
    created_by_user_id      BIGINT       NULL,
    created_at              DATETIME(6)  NOT NULL,
    CONSTRAINT uk_lj_reference UNIQUE (reference),
    CONSTRAINT uk_lj_idem UNIQUE (idempotency_key),
    CONSTRAINT fk_lj_reverses FOREIGN KEY (reverses_journal_id) REFERENCES ledger_journals (id),
    INDEX idx_lj_tx (related_transaction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE ledger_entries (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    journal_id  BIGINT      NOT NULL,
    account_id  BIGINT      NOT NULL,
    direction   VARCHAR(6)  NOT NULL,   -- DEBIT / CREDIT
    amount      BIGINT      NOT NULL,
    currency    CHAR(3)     NOT NULL DEFAULT 'XAF',
    created_at  DATETIME(6) NOT NULL,
    CONSTRAINT ck_le_amount CHECK (amount > 0),
    CONSTRAINT ck_le_direction CHECK (direction IN ('DEBIT','CREDIT')),
    CONSTRAINT fk_le_journal FOREIGN KEY (journal_id) REFERENCES ledger_journals (id),
    CONSTRAINT fk_le_account FOREIGN KEY (account_id) REFERENCES ledger_accounts (id),
    INDEX idx_le_account (account_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Écritures immuables (CDC §7.2)
CREATE TRIGGER trg_le_no_update BEFORE UPDATE ON ledger_entries
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries are immutable';
CREATE TRIGGER trg_le_no_delete BEFORE DELETE ON ledger_entries
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries are immutable';
CREATE TRIGGER trg_lj_no_update BEFORE UPDATE ON ledger_journals
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_journals are immutable';
CREATE TRIGGER trg_lj_no_delete BEFORE DELETE ON ledger_journals
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_journals are immutable';

CREATE TABLE commission_rules (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    category         VARCHAR(40)   NOT NULL,
    label_fr         VARCHAR(255)  NOT NULL,
    label_en         VARCHAR(255)  NOT NULL,
    rule_version     INT           NOT NULL,
    rate_percent     DECIMAL(7,4)  NOT NULL,
    payer_share_pct  DECIMAL(5,2)  NULL,      -- part supportée par le payeur (client / expéditeur)
    payee_share_pct  DECIMAL(5,2)  NULL,      -- part déduite du bénéficiaire (fournisseur / destinataire)
    rounding_mode    VARCHAR(20)   NULL,      -- NULL = non décidé (D4) : calcul non entier refusé
    status           VARCHAR(25)   NOT NULL,  -- PENDING_VALIDATION / ACTIVE / RETIRED
    note             VARCHAR(500)  NULL,
    effective_from   DATETIME(6)   NULL,
    effective_to     DATETIME(6)   NULL,
    created_by       BIGINT        NULL,
    approved_by      BIGINT        NULL,
    created_at       DATETIME(6)   NOT NULL,
    CONSTRAINT uk_cr_version UNIQUE (category, rule_version),
    INDEX idx_cr_active (category, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE commission_calculations (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    rule_id        BIGINT        NOT NULL,
    category       VARCHAR(40)   NOT NULL,
    rule_version   INT           NOT NULL,
    base_amount    BIGINT        NOT NULL,
    rate_percent   DECIMAL(7,4)  NOT NULL,
    total          BIGINT        NOT NULL,
    payer_part     BIGINT        NOT NULL,
    payee_part     BIGINT        NOT NULL,
    subject_type   VARCHAR(30)   NOT NULL,
    subject_ref    VARCHAR(40)   NOT NULL,
    created_at     DATETIME(6)   NOT NULL,
    CONSTRAINT fk_cc_rule FOREIGN KEY (rule_id) REFERENCES commission_rules (id),
    INDEX idx_cc_subject (subject_type, subject_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE fee_rules (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    operation       VARCHAR(20)   NOT NULL,   -- DEPOSIT / PAYOUT
    method          VARCHAR(30)   NOT NULL,   -- MTN_MOMO / ORANGE_MONEY / BANK_TRANSFER / CARD
    rule_version    INT           NOT NULL,
    fixed_amount    BIGINT        NOT NULL DEFAULT 0,
    rate_percent    DECIMAL(7,4)  NOT NULL DEFAULT 0,
    min_amount      BIGINT        NULL,
    max_amount      BIGINT        NULL,
    rounding_mode   VARCHAR(20)   NULL,
    status          VARCHAR(25)   NOT NULL,
    effective_from  DATETIME(6)   NULL,
    effective_to    DATETIME(6)   NULL,
    created_by      BIGINT        NULL,
    approved_by     BIGINT        NULL,
    created_at      DATETIME(6)   NOT NULL,
    CONSTRAINT uk_fr_version UNIQUE (operation, method, rule_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE limit_rules (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    operation       VARCHAR(20)  NOT NULL,
    account_type    VARCHAR(20)  NULL,
    kyc_status      VARCHAR(20)  NULL,
    period          VARCHAR(10)  NOT NULL,   -- OPERATION / DAY / MONTH
    max_amount      BIGINT       NULL,
    max_count       INT          NULL,
    status          VARCHAR(25)  NOT NULL,
    created_by      BIGINT       NULL,
    approved_by     BIGINT       NULL,
    created_at      DATETIME(6)  NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE config_change_requests (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    change_type       VARCHAR(40)  NOT NULL,   -- ACTIVATE_COMMISSION_RULE / ACTIVATE_FEE_RULE
    target_id         BIGINT       NOT NULL,
    summary           VARCHAR(500) NOT NULL,
    status            VARCHAR(20)  NOT NULL,   -- PENDING / APPROVED / REJECTED
    requested_by      BIGINT       NOT NULL,
    requested_at      DATETIME(6)  NOT NULL,
    decided_by        BIGINT       NULL,
    decided_at        DATETIME(6)  NULL,
    decision_comment  VARCHAR(500) NULL,
    version           BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT fk_ccr_req FOREIGN KEY (requested_by) REFERENCES users (id),
    CONSTRAINT fk_ccr_dec FOREIGN KEY (decided_by) REFERENCES users (id),
    INDEX idx_ccr_status (status, requested_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_providers (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    code         VARCHAR(40)  NOT NULL,
    name         VARCHAR(100) NOT NULL,
    method       VARCHAR(30)  NOT NULL,
    environment  VARCHAR(10)  NOT NULL,
    enabled      BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   DATETIME(6)  NOT NULL,
    CONSTRAINT uk_pp_code UNIQUE (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payments (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference           VARCHAR(40)  NOT NULL,
    idempotency_key     VARCHAR(120) NOT NULL,
    user_id             BIGINT       NOT NULL,
    purpose             VARCHAR(30)  NOT NULL,   -- DEPOSIT / TRANSACTION_PAYMENT
    transaction_id      BIGINT       NULL,
    provider_code       VARCHAR(40)  NOT NULL,
    method              VARCHAR(30)  NOT NULL,
    provider_reference  VARCHAR(120) NULL,
    amount              BIGINT       NOT NULL,
    fee                 BIGINT       NOT NULL DEFAULT 0,
    status              VARCHAR(20)  NOT NULL,   -- PENDING / CONFIRMED / FAILED / UNKNOWN
    environment         VARCHAR(10)  NOT NULL,
    confirmed_at        DATETIME(6)  NULL,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_pay_ref UNIQUE (reference),
    CONSTRAINT uk_pay_idem UNIQUE (user_id, idempotency_key),
    CONSTRAINT uk_pay_provider_ref UNIQUE (provider_code, provider_reference),
    CONSTRAINT ck_pay_amount CHECK (amount > 0),
    CONSTRAINT fk_pay_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_pay_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    INDEX idx_pay_status (status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_webhook_events (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    provider_code    VARCHAR(40)  NOT NULL,
    event_id         VARCHAR(120) NOT NULL,
    payload          TEXT         NOT NULL,
    signature_valid  BOOLEAN      NOT NULL,
    processed_at     DATETIME(6)  NULL,
    created_at       DATETIME(6)  NOT NULL,
    CONSTRAINT uk_pwe_event UNIQUE (provider_code, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payout_destinations (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id              BIGINT        NOT NULL,
    method               VARCHAR(30)   NOT NULL,
    holder_name          VARCHAR(200)  NOT NULL,
    account_encrypted    VARCHAR(500)  NOT NULL,   -- AES-GCM
    account_masked       VARCHAR(40)   NOT NULL,
    verified             BOOLEAN       NOT NULL DEFAULT FALSE,
    is_primary           BOOLEAN       NOT NULL DEFAULT FALSE,
    disabled_at          DATETIME(6)   NULL,
    verified_at          DATETIME(6)   NULL,
    created_at           DATETIME(6)   NOT NULL,
    CONSTRAINT fk_pd_user FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX idx_pd_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payouts (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference           VARCHAR(40)  NOT NULL,
    idempotency_key     VARCHAR(120) NOT NULL,
    user_id             BIGINT       NOT NULL,
    destination_id      BIGINT       NOT NULL,
    amount              BIGINT       NOT NULL,
    fee                 BIGINT       NOT NULL,
    status              VARCHAR(20)  NOT NULL,   -- RESERVED / SENT / CONFIRMED / FAILED
    provider_reference  VARCHAR(120) NULL,
    environment         VARCHAR(10)  NOT NULL,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_po_ref UNIQUE (reference),
    CONSTRAINT uk_po_idem UNIQUE (user_id, idempotency_key),
    CONSTRAINT ck_po_amount CHECK (amount > 0),
    CONSTRAINT fk_po_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_po_dest FOREIGN KEY (destination_id) REFERENCES payout_destinations (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE transfers (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference          VARCHAR(40)  NOT NULL,
    idempotency_key    VARCHAR(120) NOT NULL,
    sender_user_id     BIGINT       NOT NULL,
    recipient_user_id  BIGINT       NOT NULL,
    amount             BIGINT       NOT NULL,
    sender_fee         BIGINT       NOT NULL,
    recipient_fee      BIGINT       NOT NULL,
    commission_rule_id BIGINT       NOT NULL,
    status             VARCHAR(20)  NOT NULL,
    environment        VARCHAR(10)  NOT NULL,
    created_at         DATETIME(6)  NOT NULL,
    CONSTRAINT uk_tr_ref UNIQUE (reference),
    CONSTRAINT uk_tr_idem UNIQUE (sender_user_id, idempotency_key),
    CONSTRAINT ck_tr_amount CHECK (amount > 0),
    CONSTRAINT ck_tr_parties CHECK (sender_user_id <> recipient_user_id),
    CONSTRAINT fk_tr_sender FOREIGN KEY (sender_user_id) REFERENCES users (id),
    CONSTRAINT fk_tr_recipient FOREIGN KEY (recipient_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reconciliation_records (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    provider_code      VARCHAR(40)  NOT NULL,
    payment_reference  VARCHAR(40)  NULL,
    provider_reference VARCHAR(120) NULL,
    kifaa_amount       BIGINT       NULL,
    provider_amount    BIGINT       NULL,
    status             VARCHAR(20)  NOT NULL,   -- MATCHED / MISMATCH / MISSING_PROVIDER / MISSING_KIFAA
    details            VARCHAR(500) NULL,
    created_at         DATETIME(6)  NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
