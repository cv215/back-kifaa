-- Juridique et conservation des données
-- 1. Acceptation des CGU et de la politique de confidentialité : version acceptée et date, à l'inscription
--    (le prestataire doit pouvoir prouver le consentement du consommateur : loi n° 2010/021, art. 26).
-- 2. Date de clôture du compte : point de départ de la durée de conservation des pièces d'identité.
-- 3. Purge des pièces d'identité (fichiers) à l'échéance : la ligne reste comme trace, le fichier est détruit.
ALTER TABLE users
    ADD COLUMN terms_version     VARCHAR(20) NULL,
    ADD COLUMN terms_accepted_at DATETIME(6) NULL,
    ADD COLUMN closed_at         DATETIME(6) NULL;

UPDATE users SET closed_at = COALESCE(deletion_scheduled_at, updated_at) WHERE status = 'CLOSED';

CREATE INDEX idx_users_closed ON users (status, closed_at);

ALTER TABLE identity_documents
    ADD COLUMN purged_at DATETIME(6) NULL;
