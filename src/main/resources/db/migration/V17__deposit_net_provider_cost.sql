-- Dépôt « net » : le client paie exactement le montant demandé et ce montant est crédité tel quel sur son compte KIFAA.
-- Les frais du prestataire de paiement (ex. SasPay) sont pris en charge par KIFAA : ils sont calculés avec la règle de frais
-- DEPOSIT validée pour le moyen de paiement, figés sur le paiement à l'initiation et comptabilisés en charge
-- (compte PLATFORM_PROVIDER_FEES) à la confirmation. payments.fee (frais facturés au client) vaut désormais 0 pour un dépôt.
ALTER TABLE payments
    ADD COLUMN provider_cost BIGINT NOT NULL DEFAULT 0 AFTER fee;
