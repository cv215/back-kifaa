-- KIFAA V3 : transactions, versions des conditions, livraison, litiges

CREATE TABLE transactions (
    id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
    reference              VARCHAR(30)  NOT NULL,   -- ID de transaction (distinct de l'ID utilisateur)
    type                   VARCHAR(20)  NOT NULL,   -- PURCHASE / SERVICE
    status                 VARCHAR(30)  NOT NULL,
    client_user_id         BIGINT       NOT NULL,
    supplier_user_id       BIGINT       NOT NULL,
    initiator_user_id      BIGINT       NOT NULL,
    current_terms_version  INT          NOT NULL,
    funded_at              DATETIME(6)  NULL,
    shipped_at             DATETIME(6)  NULL,
    received_at            DATETIME(6)  NULL,
    release_eligible_at    DATETIME(6)  NULL,
    completed_at           DATETIME(6)  NULL,
    environment            VARCHAR(10)  NOT NULL,
    created_at             DATETIME(6)  NOT NULL,
    updated_at             DATETIME(6)  NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_tx_reference UNIQUE (reference),
    CONSTRAINT ck_tx_parties CHECK (client_user_id <> supplier_user_id),
    CONSTRAINT fk_tx_client FOREIGN KEY (client_user_id) REFERENCES users (id),
    CONSTRAINT fk_tx_supplier FOREIGN KEY (supplier_user_id) REFERENCES users (id),
    CONSTRAINT fk_tx_initiator FOREIGN KEY (initiator_user_id) REFERENCES users (id),
    INDEX idx_tx_client (client_user_id, created_at),
    INDEX idx_tx_supplier (supplier_user_id, created_at),
    INDEX idx_tx_release (status, release_eligible_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE transaction_terms_versions (
    id                       BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id           BIGINT        NOT NULL,
    version_no               INT           NOT NULL,
    amount                   BIGINT        NOT NULL,
    description              TEXT          NOT NULL,
    delivery_mode            VARCHAR(30)   NOT NULL,
    shipping_delay_days      INT           NOT NULL,
    proposed_by_user_id      BIGINT        NOT NULL,
    client_accepted_at       DATETIME(6)   NULL,
    supplier_accepted_at     DATETIME(6)   NULL,
    commission_rule_id       BIGINT        NOT NULL,
    commission_category      VARCHAR(40)   NOT NULL,
    commission_rule_version  INT           NOT NULL,
    commission_rate          DECIMAL(7,4)  NOT NULL,
    commission_total         BIGINT        NOT NULL,
    client_fee               BIGINT        NOT NULL,
    supplier_fee             BIGINT        NOT NULL,
    client_total             BIGINT        NOT NULL,
    supplier_net             BIGINT        NOT NULL,
    created_at               DATETIME(6)   NOT NULL,
    CONSTRAINT uk_terms_version UNIQUE (transaction_id, version_no),
    CONSTRAINT ck_terms_amount CHECK (amount > 0),
    CONSTRAINT fk_terms_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_terms_proposer FOREIGN KEY (proposed_by_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE transaction_status_history (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id  BIGINT       NOT NULL,
    from_status     VARCHAR(30)  NULL,
    to_status       VARCHAR(30)  NOT NULL,
    actor_user_id   BIGINT       NULL,
    comment         VARCHAR(500) NULL,
    created_at      DATETIME(6)  NOT NULL,
    CONSTRAINT fk_tsh_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    INDEX idx_tsh_tx (transaction_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TRIGGER trg_tsh_no_update BEFORE UPDATE ON transaction_status_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_status_history is append-only';
CREATE TRIGGER trg_tsh_no_delete BEFORE DELETE ON transaction_status_history
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_status_history is append-only';

CREATE TABLE delivery_events (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id  BIGINT       NOT NULL,
    event_type      VARCHAR(30)  NOT NULL,   -- SHIPPED / HANDOVER_OTP_ISSUED / HANDOVER_CONFIRMED / RECEIVED
    actor_user_id   BIGINT       NOT NULL,
    note            VARCHAR(500) NULL,
    created_at      DATETIME(6)  NOT NULL,
    CONSTRAINT fk_de_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    INDEX idx_de_tx (transaction_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE handover_otps (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id  BIGINT      NOT NULL,
    code_hash       CHAR(64)    NOT NULL,
    attempts        INT         NOT NULL DEFAULT 0,
    expires_at      DATETIME(6) NOT NULL,
    consumed_at     DATETIME(6) NULL,
    created_at      DATETIME(6) NOT NULL,
    CONSTRAINT fk_ho_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE disputes (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id      BIGINT       NOT NULL,
    opened_by_user_id   BIGINT       NOT NULL,
    reason              TEXT         NOT NULL,
    status              VARCHAR(20)  NOT NULL,   -- OPEN / DECIDED
    decision_type       VARCHAR(30)  NULL,       -- RELEASE_TO_SUPPLIER / FULL_REFUND / PARTIAL_REFUND / OTHER_AGREEMENT
    decision_reason     TEXT         NULL,
    client_refund       BIGINT       NULL,
    supplier_amount     BIGINT       NULL,
    platform_amount     BIGINT       NULL,
    decided_by_user_id  BIGINT       NULL,
    decided_at          DATETIME(6)  NULL,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT fk_disp_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_disp_opener FOREIGN KEY (opened_by_user_id) REFERENCES users (id),
    INDEX idx_disp_status (status, created_at),
    INDEX idx_disp_tx (transaction_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
