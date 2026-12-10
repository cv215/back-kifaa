-- Preuves de livraison (photos) déposées par le fournisseur / l'entreprise :
--   SHIPPING_RECEIPT : reçu d'expédition (modes Expédition et Importation)
--   PARCEL           : photo du colis expédié (modes Expédition et Importation)
--   ARRIVAL          : photo lisible du colis arrivé + message (mode Importation)
--   WITH_CLIENT      : photo du colis avec le client (livraison par le fournisseur, remise en main propre)
-- Consultables et téléchargeables par les deux parties et le personnel autorisé (TX_READ_ALL, consultation journalisée).
-- Ce sont des preuves en cas de litige : ajout seul, ni modification ni suppression.
CREATE TABLE delivery_proofs (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    transaction_id     BIGINT       NOT NULL,
    kind               VARCHAR(30)  NOT NULL,
    note               VARCHAR(500) NULL,
    storage_key        VARCHAR(255) NOT NULL,
    original_filename  VARCHAR(200) NULL,
    content_type       VARCHAR(50)  NOT NULL,
    size_bytes         BIGINT       NOT NULL,
    sha256             CHAR(64)     NOT NULL,
    uploaded_by        BIGINT       NOT NULL,
    created_at         DATETIME(6)  NOT NULL,
    CONSTRAINT fk_dp_tx FOREIGN KEY (transaction_id) REFERENCES transactions (id),
    CONSTRAINT fk_dp_user FOREIGN KEY (uploaded_by) REFERENCES users (id),
    INDEX idx_dp_tx (transaction_id, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TRIGGER trg_dp_no_update BEFORE UPDATE ON delivery_proofs
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'delivery_proofs is append-only';
CREATE TRIGGER trg_dp_no_delete BEFORE DELETE ON delivery_proofs
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'delivery_proofs is append-only';
