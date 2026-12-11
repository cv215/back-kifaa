-- Fichiers des utilisateurs (photos de profil, pièces d'identité, preuves, pièces jointes) stockés dans MySQL.
-- Le contenu est chiffré par l'application (AES-256-GCM, clé DATA_ENCRYPTION_KEY) AVANT l'écriture :
-- un accès à la base ou à une sauvegarde ne donne pas accès aux documents.
-- Le fichier chiffré est découpé en morceaux de 256 Ko : chaque requête reste sous la limite max_allowed_packet du serveur.
CREATE TABLE stored_files (
    object_key  VARCHAR(255) NOT NULL,
    chunk_no    INT          NOT NULL,
    content     MEDIUMBLOB   NOT NULL,
    created_at  TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (object_key, chunk_no)
) ENGINE = InnoDB;
