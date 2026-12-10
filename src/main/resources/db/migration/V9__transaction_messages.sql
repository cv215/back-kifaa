-- Messagerie transactionnelle (CDC phase 7) : texte et pièces jointes (photos, vidéos, PDF) entre les deux parties.
-- Les messages servent de preuves en cas de litige : ils sont en ajout seul (ni modification ni suppression).
CREATE TABLE transaction_messages (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id   BIGINT        NOT NULL,
    sender_user_id   BIGINT        NOT NULL,
    body             VARCHAR(2000) NULL,
    created_at       DATETIME(6)   NOT NULL,
    CONSTRAINT fk_msg_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_msg_sender FOREIGN KEY (sender_user_id) REFERENCES users (id),
    INDEX idx_msg_tx (transaction_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE transaction_message_attachments (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    message_id         BIGINT       NOT NULL,
    transaction_id     BIGINT       NOT NULL,
    storage_key        VARCHAR(255) NOT NULL,
    original_filename  VARCHAR(200) NULL,
    content_type       VARCHAR(50)  NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    sha256             CHAR(64)     NOT NULL,
    created_at         DATETIME(6)  NOT NULL,
    CONSTRAINT fk_att_msg FOREIGN KEY (message_id) REFERENCES transaction_messages (id),
    CONSTRAINT fk_att_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    INDEX idx_att_msg (message_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Dernier message lu par chaque partie (compteur de messages non lus).
CREATE TABLE transaction_message_reads (
    user_id               BIGINT      NOT NULL,
    transaction_id        BIGINT      NOT NULL,
    last_read_message_id  BIGINT      NOT NULL,
    updated_at            DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id, transaction_id),
    CONSTRAINT fk_read_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_read_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TRIGGER trg_msg_no_update BEFORE UPDATE ON transaction_messages
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_messages is append-only';
CREATE TRIGGER trg_msg_no_delete BEFORE DELETE ON transaction_messages
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_messages is append-only';
CREATE TRIGGER trg_att_no_update BEFORE UPDATE ON transaction_message_attachments
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_message_attachments is append-only';
CREATE TRIGGER trg_att_no_delete BEFORE DELETE ON transaction_message_attachments
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'transaction_message_attachments is append-only';
