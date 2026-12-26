-- Arrivée sur le lieu de livraison, partagée depuis MyWakaCM (position GPS du moment + photo prise à l'instant).
--   delivery_arrival_requests : demande à usage unique créée par le fournisseur (pour lui-même ou pour son livreur) ;
--                               seule l'empreinte du jeton est gardée.
--   delivery_arrivals         : arrivée reçue de MyWakaCM (requête signée entre serveurs). La photo est une preuve
--                               de livraison (delivery_proofs, kind ON_SITE) ; les contrôles d'authenticité sont
--                               recalculés quand un administrateur revérifie auprès de MyWakaCM.
CREATE TABLE delivery_arrival_requests (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id  BIGINT      NOT NULL,
    token_hash      CHAR(64)    NOT NULL,
    created_by      BIGINT      NOT NULL,
    for_courier     BOOLEAN     NOT NULL DEFAULT FALSE,
    expires_at      DATETIME(6) NOT NULL,
    used_at         DATETIME(6) NULL,
    created_at      DATETIME(6) NOT NULL,
    CONSTRAINT uk_dar_token UNIQUE (token_hash),
    CONSTRAINT fk_dar_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_dar_user FOREIGN KEY (created_by) REFERENCES users (id),
    INDEX idx_dar_tx (transaction_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE delivery_arrivals (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id    BIGINT       NOT NULL,
    request_id        BIGINT       NOT NULL,
    proof_id          BIGINT       NOT NULL,
    latitude          DOUBLE       NOT NULL,
    longitude         DOUBLE       NOT NULL,
    accuracy_m        DOUBLE       NOT NULL,
    mocked            BOOLEAN      NULL,
    address           VARCHAR(300) NULL,
    courier_name      VARCHAR(120) NULL,
    for_courier       BOOLEAN      NOT NULL,
    taken_at          DATETIME(6)  NOT NULL,
    received_at       DATETIME(6)  NOT NULL,
    wakacm_reference  VARCHAR(40)  NOT NULL,
    wakacm_token_enc  VARCHAR(600) NOT NULL,
    photo_sha256      CHAR(64)     NOT NULL,
    verify_status     VARCHAR(20)  NOT NULL,
    verify_checks     TEXT         NULL,
    verified_at       DATETIME(6)  NULL,
    verified_by       BIGINT       NULL,
    CONSTRAINT uk_da_request UNIQUE (request_id),
    CONSTRAINT fk_da_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_da_request FOREIGN KEY (request_id) REFERENCES delivery_arrival_requests (id),
    CONSTRAINT fk_da_proof FOREIGN KEY (proof_id) REFERENCES delivery_proofs (id),
    INDEX idx_da_tx (transaction_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
