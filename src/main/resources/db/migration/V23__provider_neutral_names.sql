-- Changement de prestataire de paiement : les colonnes de frais portent un nom indépendant du prestataire.
-- Renommage seul : aucune valeur modifiée (les journaux restent append-only).
ALTER TABLE user_financial_states RENAME COLUMN uncovered_saspay_fees TO uncovered_provider_fees;
ALTER TABLE financial_operations RENAME COLUMN saspay_fee TO provider_fee;
ALTER TABLE payouts RENAME COLUMN actual_saspay_fee TO actual_provider_fee;
UPDATE permissions SET description = 'Voir le solde réel après frais du prestataire de paiement (SP) des comptes'
WHERE code = 'FINANCE_REAL_BALANCE_READ';
