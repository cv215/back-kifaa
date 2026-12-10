-- KIFAA V14 : messagerie (discussions directes et service client), présence des utilisateurs,
-- prospects (visiteurs non inscrits ayant donné leur accord pour être recontactés), nouveaux rôles du personnel.

-- Présence : dernière activité (mise à jour au plus une fois par minute).
ALTER TABLE users ADD COLUMN last_seen_at DATETIME(6) NULL;
CREATE INDEX idx_users_last_seen ON users (last_seen_at);

-- Conversations : DIRECT (deux comptes) ou SUPPORT (un utilisateur et l'équipe du service client).
CREATE TABLE chat_conversations (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    kind                  VARCHAR(10)  NOT NULL,
    pair_key              VARCHAR(48)  NOT NULL,            -- D:<petit id>:<grand id> ou S:<id utilisateur> (unicité)
    user_a_id             BIGINT       NOT NULL,            -- DIRECT : un des deux comptes ; SUPPORT : l'utilisateur
    user_b_id             BIGINT       NULL,                -- DIRECT : l'autre compte ; SUPPORT : NULL (équipe)
    created_by            BIGINT       NOT NULL,
    created_at            DATETIME(6)  NOT NULL,
    last_message_at       DATETIME(6)  NULL,
    last_message_id       BIGINT       NULL,
    last_sender_id        BIGINT       NULL,
    last_preview          VARCHAR(160) NULL,
    UNIQUE KEY uq_chat_pair (pair_key),
    CONSTRAINT fk_chat_a FOREIGN KEY (user_a_id) REFERENCES users (id),
    CONSTRAINT fk_chat_b FOREIGN KEY (user_b_id) REFERENCES users (id),
    INDEX idx_chat_a (user_a_id, last_message_at),
    INDEX idx_chat_b (user_b_id, last_message_at),
    INDEX idx_chat_kind (kind, last_message_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE chat_messages (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    conversation_id  BIGINT        NOT NULL,
    sender_user_id   BIGINT        NOT NULL,
    body             VARCHAR(2000) NOT NULL,
    created_at       DATETIME(6)   NOT NULL,
    CONSTRAINT fk_chatmsg_conv FOREIGN KEY (conversation_id) REFERENCES chat_conversations (id),
    CONSTRAINT fk_chatmsg_sender FOREIGN KEY (sender_user_id) REFERENCES users (id),
    INDEX idx_chatmsg_conv (conversation_id, id),
    INDEX idx_chatmsg_sender (sender_user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Dernier message lu, par lecteur. reader_id = 0 : l'équipe du service client (lecture partagée).
CREATE TABLE chat_reads (
    conversation_id       BIGINT      NOT NULL,
    reader_id             BIGINT      NOT NULL,
    last_read_message_id  BIGINT      NOT NULL,
    updated_at            DATETIME(6) NOT NULL,
    PRIMARY KEY (conversation_id, reader_id),
    CONSTRAINT fk_chatread_conv FOREIGN KEY (conversation_id) REFERENCES chat_conversations (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Un utilisateur peut bloquer un autre compte en discussion directe.
CREATE TABLE chat_blocks (
    blocker_id  BIGINT      NOT NULL,
    blocked_id  BIGINT      NOT NULL,
    created_at  DATETIME(6) NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT fk_chatblock_a FOREIGN KEY (blocker_id) REFERENCES users (id),
    CONSTRAINT fk_chatblock_b FOREIGN KEY (blocked_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Prospects : visiteurs non inscrits qui ont laissé un e-mail et/ou un numéro WhatsApp avec leur accord explicite.
CREATE TABLE leads (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    visitor_hash        CHAR(64)     NULL,                 -- lien avec les pages vues (même hachage que site_visits)
    first_name          VARCHAR(100) NULL,
    email               VARCHAR(190) NULL,
    phone               VARCHAR(30)  NULL,
    consent_email       BOOLEAN      NOT NULL DEFAULT FALSE,
    consent_whatsapp    BOOLEAN      NOT NULL DEFAULT FALSE,
    consent_text        VARCHAR(400) NOT NULL,             -- texte exact accepté (preuve du consentement)
    consented_at        DATETIME(6)  NOT NULL,
    language            VARCHAR(5)   NULL,
    source_path         VARCHAR(160) NULL,
    unsubscribe_token   CHAR(43)     NOT NULL,
    opted_out_at        DATETIME(6)  NULL,
    last_contacted_at   DATETIME(6)  NULL,
    contact_count       INT          NOT NULL DEFAULT 0,
    created_at          DATETIME(6)  NOT NULL,
    updated_at          DATETIME(6)  NOT NULL,
    UNIQUE KEY uq_leads_token (unsubscribe_token),
    INDEX idx_leads_email (email),
    INDEX idx_leads_phone (phone),
    INDEX idx_leads_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE lead_contacts (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    lead_id     BIGINT       NOT NULL,
    channel     VARCHAR(10)  NOT NULL,                     -- EMAIL / WHATSAPP
    subject     VARCHAR(200) NULL,
    sent_by     BIGINT       NOT NULL,
    sent_at     DATETIME(6)  NOT NULL,
    CONSTRAINT fk_leadcontact_lead FOREIGN KEY (lead_id) REFERENCES leads (id) ON DELETE CASCADE,
    INDEX idx_leadcontact_lead (lead_id, sent_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Nouvelles permissions et rôles attribuables par le super administrateur.
INSERT INTO permissions (code, description) VALUES
 ('SUPPORT_CHAT',       'Lire et répondre aux messages du service client, écrire aux utilisateurs'),
 ('USER_ACTIVITY_READ', 'Voir les clients, fournisseurs et entreprises actifs'),
 ('CHAT_ANYONE',        'Écrire directement à n''importe quel compte (personnel compris)'),
 ('LEADS_MANAGE',       'Voir et relancer les visiteurs ayant accepté d''être recontactés');

INSERT INTO roles (code, name, description) VALUES
 ('CHAT_AGENT',      'Service client (messagerie)', 'Répond aux messages des utilisateurs et peut leur écrire'),
 ('ACTIVITY_VIEWER', 'Suivi de l''activité',        'Voit les clients, fournisseurs et entreprises actifs'),
 ('MARKETING',       'Relance des prospects',       'Relance par e-mail ou WhatsApp les visiteurs qui l''ont accepté');

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('SUPPORT_CHAT','USER_ACTIVITY_READ','CHAT_ANYONE','LEADS_MANAGE')
WHERE r.code = 'SUPER_ADMIN';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.code IN ('SUPPORT_CHAT','USER_READ') WHERE r.code = 'CHAT_AGENT';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.code IN ('USER_ACTIVITY_READ','USER_READ') WHERE r.code = 'ACTIVITY_VIEWER';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.code IN ('LEADS_MANAGE') WHERE r.code = 'MARKETING';
