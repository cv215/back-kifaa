-- Notifications push du navigateur / téléphone (Web Push, RFC 8030/8291/8292), reçues même application fermée.
-- Un abonnement = un navigateur d'un utilisateur. Supprimé quand le service push le déclare expiré (404/410)
-- ou à la déconnexion.
CREATE TABLE push_subscriptions (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id         BIGINT        NOT NULL,
    endpoint        VARCHAR(1000) NOT NULL,
    endpoint_hash   CHAR(64)      NOT NULL,
    p256dh          VARCHAR(200)  NOT NULL,
    auth_secret     VARCHAR(100)  NOT NULL,
    user_agent      VARCHAR(255)  NULL,
    created_at      DATETIME(6)   NOT NULL,
    last_success_at DATETIME(6)   NULL,
    CONSTRAINT fk_push_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT uq_push_endpoint UNIQUE (endpoint_hash),
    INDEX idx_push_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Clé VAPID du serveur (générée au premier démarrage) ; la clé privée est chiffrée (DATA_ENCRYPTION_KEY).
CREATE TABLE web_push_keys (
    id                 INT          PRIMARY KEY,
    public_key         VARCHAR(200) NOT NULL,
    private_key_enc    TEXT         NOT NULL,
    created_at         DATETIME(6)  NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
