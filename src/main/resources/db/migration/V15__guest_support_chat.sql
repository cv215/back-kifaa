-- Service client pour les visiteurs non inscrits (page Contact).
-- Le visiteur reçoit un jeton secret (gardé dans son navigateur) ; seul son empreinte SHA-256 est enregistrée.
CREATE TABLE guest_chats (
    id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
    token_hash             CHAR(64)      NOT NULL,
    first_name             VARCHAR(100)  NOT NULL,
    email                  VARCHAR(190)  NULL,
    phone                  VARCHAR(30)   NULL,
    -- Accord pour être prévenu par e-mail quand le service client répond (case à cocher, facultatif).
    notify_email           BOOLEAN       NOT NULL DEFAULT FALSE,
    language               VARCHAR(5)    NULL,
    ip_hash                CHAR(64)      NULL,
    created_at             DATETIME(6)   NOT NULL,
    last_message_at        DATETIME(6)   NULL,
    last_preview           VARCHAR(160)  NULL,
    last_from_staff        BOOLEAN       NOT NULL DEFAULT FALSE,
    guest_last_seen_at     DATETIME(6)   NULL,
    guest_read_message_id  BIGINT        NOT NULL DEFAULT 0,
    staff_read_message_id  BIGINT        NOT NULL DEFAULT 0,
    closed_at              DATETIME(6)   NULL,
    CONSTRAINT uk_guest_token UNIQUE (token_hash),
    INDEX idx_guest_last (last_message_at),
    INDEX idx_guest_ip (ip_hash, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE guest_chat_messages (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    chat_id         BIGINT        NOT NULL,
    from_staff      BOOLEAN       NOT NULL,
    staff_user_id   BIGINT        NULL,
    body            TEXT          NOT NULL,
    created_at      DATETIME(6)   NOT NULL,
    CONSTRAINT fk_gcm_chat FOREIGN KEY (chat_id) REFERENCES guest_chats (id) ON DELETE CASCADE,
    CONSTRAINT fk_gcm_staff FOREIGN KEY (staff_user_id) REFERENCES users (id),
    INDEX idx_gcm_chat (chat_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
