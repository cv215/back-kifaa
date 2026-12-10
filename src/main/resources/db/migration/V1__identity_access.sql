-- KIFAA V1 : identité, accès, sessions, OTP, audit

CREATE TABLE users (
    id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_code              VARCHAR(20)  NOT NULL,              -- identifiant public (transferts)
    referral_code          VARCHAR(16)  NOT NULL,              -- code de parrainage, distinct
    email                  VARCHAR(190) NOT NULL,
    phone                  VARCHAR(30)  NOT NULL,
    password_hash          VARCHAR(100) NOT NULL,
    pin_hash               VARCHAR(100) NULL,
    pin_failed_attempts    INT          NOT NULL DEFAULT 0,
    pin_locked_until       DATETIME(6)  NULL,
    account_type           VARCHAR(20)  NOT NULL,              -- INDIVIDUAL / BUSINESS / STAFF
    active_mode            VARCHAR(20)  NULL,                  -- CLIENT / SUPPLIER (particuliers)
    status                 VARCHAR(20)  NOT NULL,              -- ACTIVE / SUSPENDED / CLOSED
    email_verified         BOOLEAN      NOT NULL DEFAULT FALSE,
    phone_verified         BOOLEAN      NOT NULL DEFAULT FALSE,
    failed_login_attempts  INT          NOT NULL DEFAULT 0,
    locked_until           DATETIME(6)  NULL,
    must_change_password   BOOLEAN      NOT NULL DEFAULT FALSE,
    referred_by_user_id    BIGINT       NULL,
    created_at             DATETIME(6)  NOT NULL,
    updated_at             DATETIME(6)  NOT NULL,
    version                BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT uk_users_code UNIQUE (user_code),
    CONSTRAINT uk_users_referral UNIQUE (referral_code),
    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT uk_users_phone UNIQUE (phone),
    CONSTRAINT fk_users_referrer FOREIGN KEY (referred_by_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE user_profiles (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id             BIGINT       NOT NULL,
    first_name          VARCHAR(100) NOT NULL,
    last_name           VARCHAR(100) NOT NULL,
    country             VARCHAR(2)   NOT NULL,
    city                VARCHAR(100) NOT NULL,
    preferred_language  VARCHAR(2)   NOT NULL DEFAULT 'fr',
    photo_document_id   BIGINT       NULL,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    CONSTRAINT uk_profiles_user UNIQUE (user_id),
    CONSTRAINT fk_profiles_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE roles (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    code         VARCHAR(50)  NOT NULL,
    name         VARCHAR(100) NOT NULL,
    description  VARCHAR(255) NULL,
    system_role  BOOLEAN      NOT NULL DEFAULT FALSE,
    CONSTRAINT uk_roles_code UNIQUE (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE permissions (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    code         VARCHAR(80)  NOT NULL,
    description  VARCHAR(255) NULL,
    CONSTRAINT uk_permissions_code UNIQUE (code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE role_permissions (
    role_id        BIGINT NOT NULL,
    permission_id  BIGINT NOT NULL,
    PRIMARY KEY (role_id, permission_id),
    CONSTRAINT fk_rp_role FOREIGN KEY (role_id) REFERENCES roles (id),
    CONSTRAINT fk_rp_perm FOREIGN KEY (permission_id) REFERENCES permissions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE user_roles (
    user_id      BIGINT      NOT NULL,
    role_id      BIGINT      NOT NULL,
    assigned_at  DATETIME(6) NOT NULL,
    assigned_by  BIGINT      NULL,
    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_ur_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_ur_role FOREIGN KEY (role_id) REFERENCES roles (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE user_sessions (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id             BIGINT       NOT NULL,
    refresh_token_hash  CHAR(64)     NOT NULL,
    device_id           VARCHAR(100) NOT NULL,
    ip_address          VARCHAR(64)  NULL,
    user_agent          VARCHAR(255) NULL,
    created_at          DATETIME(6)  NOT NULL,
    last_used_at        DATETIME(6)  NOT NULL,
    expires_at          DATETIME(6)  NOT NULL,
    revoked_at          DATETIME(6)  NULL,
    CONSTRAINT uk_sessions_token UNIQUE (refresh_token_hash),
    CONSTRAINT fk_sessions_user FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX idx_sessions_user (user_id, revoked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE trusted_devices (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id       BIGINT       NOT NULL,
    device_id     VARCHAR(100) NOT NULL,
    label         VARCHAR(255) NULL,
    created_at    DATETIME(6)  NOT NULL,
    last_seen_at  DATETIME(6)  NOT NULL,
    revoked_at    DATETIME(6)  NULL,
    CONSTRAINT uk_devices UNIQUE (user_id, device_id),
    CONSTRAINT fk_devices_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE otp_challenges (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id      BIGINT       NOT NULL,
    purpose      VARCHAR(40)  NOT NULL,   -- EMAIL_VERIFICATION, PHONE_VERIFICATION, NEW_DEVICE, PAYOUT_DESTINATION
    channel      VARCHAR(10)  NOT NULL,   -- EMAIL / SMS
    context      VARCHAR(200) NULL,
    code_hash    CHAR(64)     NOT NULL,
    attempts     INT          NOT NULL DEFAULT 0,
    expires_at   DATETIME(6)  NOT NULL,
    consumed_at  DATETIME(6)  NULL,
    created_at   DATETIME(6)  NOT NULL,
    CONSTRAINT fk_otp_user FOREIGN KEY (user_id) REFERENCES users (id),
    INDEX idx_otp_lookup (user_id, purpose, consumed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE referral_relationships (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    referrer_user_id  BIGINT      NOT NULL,
    referred_user_id  BIGINT      NOT NULL,
    created_at        DATETIME(6) NOT NULL,
    CONSTRAINT uk_referral_referred UNIQUE (referred_user_id),
    CONSTRAINT fk_ref_referrer FOREIGN KEY (referrer_user_id) REFERENCES users (id),
    CONSTRAINT fk_ref_referred FOREIGN KEY (referred_user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE audit_logs (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_user_id  BIGINT       NULL,
    action         VARCHAR(80)  NOT NULL,
    entity_type    VARCHAR(60)  NULL,
    entity_id      VARCHAR(60)  NULL,
    details        TEXT         NULL,
    ip_address     VARCHAR(64)  NULL,
    created_at     DATETIME(6)  NOT NULL,
    INDEX idx_audit_actor (actor_user_id, created_at),
    INDEX idx_audit_entity (entity_type, entity_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Journal d'audit non modifiable (CDC §17)
CREATE TRIGGER trg_audit_no_update BEFORE UPDATE ON audit_logs
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_logs is append-only';

CREATE TRIGGER trg_audit_no_delete BEFORE DELETE ON audit_logs
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'audit_logs is append-only';
