-- Page de paiement hébergée par l'opérateur (SasPay checkout_url) : le client doit l'ouvrir pour payer
-- (Orange Money notamment). Conservée tant que le paiement est en attente, pour pouvoir y revenir.
ALTER TABLE payments ADD COLUMN checkout_url VARCHAR(1000) NULL AFTER provider_reference;

-- Vérification active des opérations en attente (filet de sécurité des notifications SasPay).
CREATE INDEX idx_payments_status_created ON payments (status, created_at);
