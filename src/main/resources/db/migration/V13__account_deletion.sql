-- Suppression de compte demandée par l'utilisateur : délai de grâce de 30 jours pendant lequel une reconnexion
-- (mot de passe) restaure le compte. À l'échéance, les données personnelles sont anonymisées ; les traces
-- financières (grand livre, transactions, audit) et les pièces KYC sont conservées (obligations légales).
ALTER TABLE users
    ADD COLUMN deletion_requested_at DATETIME(6) NULL,
    ADD COLUMN deletion_scheduled_at DATETIME(6) NULL,
    ADD INDEX idx_users_deletion (status, deletion_scheduled_at);
