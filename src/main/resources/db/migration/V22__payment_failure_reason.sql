-- Motif d'échec communiqué par le prestataire (SasPay : attempts[].error_message), affiché à l'utilisateur.
ALTER TABLE payments ADD COLUMN failure_reason VARCHAR(300) NULL;
ALTER TABLE payouts ADD COLUMN failure_reason VARCHAR(300) NULL;
