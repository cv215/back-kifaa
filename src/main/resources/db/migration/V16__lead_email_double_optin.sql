-- Double confirmation (double opt-in) de l'e-mail des prospects : un e-mail de confirmation est envoyé à l'adresse saisie ;
-- aucune relance n'est envoyée tant que la personne n'a pas cliqué sur le lien. Empêche d'inscrire l'adresse d'un tiers.
ALTER TABLE leads
    ADD COLUMN email_confirm_hash   CHAR(64)    NULL AFTER email,      -- SHA-256 du jeton du lien (le jeton n'est jamais stocké en clair)
    ADD COLUMN email_confirm_sent_at DATETIME(6) NULL AFTER email_confirm_hash,
    ADD COLUMN email_confirm_sends  INT         NOT NULL DEFAULT 0 AFTER email_confirm_sent_at,
    ADD COLUMN email_confirmed_at   DATETIME(6) NULL AFTER email_confirm_sends,
    ADD UNIQUE KEY uq_leads_confirm (email_confirm_hash);

-- Les prospects existants n'ont jamais confirmé leur adresse : ils restent « à confirmer » (aucune relance e-mail possible
-- avant confirmation ; une demande de confirmation peut leur être envoyée depuis la console).
