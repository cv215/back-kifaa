-- Retrait : montant réellement envoyé au prestataire (MP - commission KIFAA). NULL pour les retraits antérieurs,
-- pour lesquels le montant envoyé était MP (colonne amount).
ALTER TABLE payouts ADD COLUMN sent_amount BIGINT NULL AFTER amount;
