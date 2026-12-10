-- KIFAA V5 : rôles, permissions, règles de commission issues du CDC
-- Le compte super administrateur n'est PAS créé ici : il est créé au démarrage
-- à partir des variables d'environnement (.env), mot de passe haché BCrypt.

INSERT INTO roles (code, name, description, system_role) VALUES
 ('USER',               'Utilisateur',            'Client / fournisseur particulier', TRUE),
 ('BUSINESS',           'Entreprise',             'Compte entreprise', TRUE),
 ('SUPER_ADMIN',        'Super administrateur',   'Paramètres globaux ; soumis à la séparation des tâches', TRUE),
 ('ADMIN',              'Administrateur',         'Administration selon permissions', TRUE),
 ('VERIFICATION_AGENT', 'Agent de vérification',  'Examen KYC/KYB', TRUE),
 ('FINANCE_AGENT',      'Agent financier',        'Suivi financier et rapprochement', TRUE),
 ('DISPUTE_AGENT',      'Agent de litiges',       'Examen et décision des litiges', TRUE),
 ('SUPPORT',            'Support',                'Traitement des tickets', TRUE),
 ('AUDITOR',            'Auditeur',               'Lecture du journal d''audit et des rapports', TRUE);

INSERT INTO permissions (code, description) VALUES
 ('USER_READ',        'Consulter les utilisateurs'),
 ('USER_MANAGE',      'Suspendre / réactiver des utilisateurs'),
 ('STAFF_MANAGE',     'Créer des comptes du personnel et attribuer des rôles'),
 ('KYC_REVIEW',       'Valider ou rejeter les dossiers KYC/KYB'),
 ('KYC_DOCUMENT_READ','Consulter les pièces d''identité'),
 ('TX_READ_ALL',      'Consulter toutes les transactions'),
 ('FINANCE_READ',     'Consulter le grand livre et les paiements'),
 ('CONFIG_REQUEST',   'Proposer un changement de paramètre sensible'),
 ('CONFIG_APPROVE',   'Approuver un changement proposé par une autre personne'),
 ('DISPUTE_MANAGE',   'Examiner et décider les litiges'),
 ('AUDIT_READ',       'Consulter le journal d''audit'),
 ('DASHBOARD_ADMIN',  'Voir le tableau de bord administratif');

-- SUPER_ADMIN : tout ; la séparation des tâches est imposée par le code (pas d'auto-approbation)
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r CROSS JOIN permissions p WHERE r.code = 'SUPER_ADMIN';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('USER_READ','USER_MANAGE','TX_READ_ALL','CONFIG_REQUEST','CONFIG_APPROVE','AUDIT_READ','DASHBOARD_ADMIN')
WHERE r.code = 'ADMIN';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('USER_READ','KYC_REVIEW','KYC_DOCUMENT_READ')
WHERE r.code = 'VERIFICATION_AGENT';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('USER_READ','TX_READ_ALL','FINANCE_READ','DASHBOARD_ADMIN')
WHERE r.code = 'FINANCE_AGENT';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('USER_READ','TX_READ_ALL','DISPUTE_MANAGE')
WHERE r.code = 'DISPUTE_AGENT';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('USER_READ')
WHERE r.code = 'SUPPORT';

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p
  ON p.code IN ('AUDIT_READ','FINANCE_READ','TX_READ_ALL','DASHBOARD_ADMIN')
WHERE r.code = 'AUDITOR';

-- Règles de commission (CDC §13.1). Seule la règle validée par l'exemple chiffré du CDC (§13.2) est ACTIVE.
-- rounding_mode laissé NULL : décision D4 non prise.
INSERT INTO commission_rules (category, label_fr, label_en, rule_version, rate_percent, payer_share_pct, payee_share_pct, rounding_mode, status, note, effective_from, created_at) VALUES
 ('PURCHASE_BY_CLIENT',   'Achat effectué par un client', 'Purchase made by a client', 1, 5.0000, 50.00, 50.00, NULL, 'ACTIVE',
  'CDC §13.2 : 100 000 FCFA -> client 102 500, fournisseur 97 500, plateforme 5 000', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)),
 ('PURCHASE_BY_SUPPLIER', 'Transaction d''achat effectuée par un fournisseur (libellé à confirmer)', 'Purchase made by a supplier (label to confirm)', 1, 4.0000, NULL, NULL, NULL, 'PENDING_VALIDATION',
  'D1/D3 : libellé et partage à confirmer', NULL, UTC_TIMESTAMP(6)),
 ('PURCHASE_BY_INDIVIDUAL','Transaction d''achat effectuée par un particulier (libellé à confirmer)', 'Purchase made by an individual (label to confirm)', 1, 3.0000, NULL, NULL, NULL, 'PENDING_VALIDATION',
  'D1/D3 : libellé et partage à confirmer', NULL, UTC_TIMESTAMP(6)),
 ('TRANSFER_BY_CLIENT',   'Envoi d''argent par un client', 'Money sent by a client', 1, 3.0000, NULL, NULL, NULL, 'PENDING_VALIDATION',
  'D6 : libellé et répartition des frais à confirmer', NULL, UTC_TIMESTAMP(6)),
 ('TRANSFER_BY_SUPPLIER', 'Envoi d''argent par un fournisseur', 'Money sent by a supplier', 1, 2.0000, NULL, NULL, NULL, 'PENDING_VALIDATION',
  'D6 : libellé et répartition des frais à confirmer', NULL, UTC_TIMESTAMP(6)),
 ('TRANSFER_BY_BUSINESS', 'Envoi d''argent par une entreprise', 'Money sent by a business', 1, 1.0000, NULL, NULL, NULL, 'PENDING_VALIDATION',
  'D6 : libellé et répartition des frais à confirmer', NULL, UTC_TIMESTAMP(6));

-- Prestataire de simulation technique : jamais utilisable en profil prod.
INSERT INTO payment_providers (code, name, method, environment, enabled, created_at) VALUES
 ('SANDBOX', 'Simulation technique (aucun argent réel)', 'SANDBOX', 'SANDBOX', TRUE, UTC_TIMESTAMP(6));
