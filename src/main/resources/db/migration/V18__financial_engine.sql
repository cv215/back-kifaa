-- =====================================================================================================
-- Moteur financier centralisé de KIFAA (instruction technique du 9 déc. 2026).
-- Variables : SD (solde disponible, visible client) = compte USER_AVAILABLE du grand livre ;
--             SP (solde réel après frais SASPAY, administration uniquement) = SD - frais SASPAY non recouvrés ;
--             CP (commission KIFAA) ; SA (solde administratif) = compte PLATFORM_COMMISSION.
-- Aucune donnée historique n'est recalculée : au démarrage, SP = SD pour tous les comptes existants (écart nul).
-- Aucune règle n'est active : la version 1 est intégrée EN ATTENTE et doit être complétée puis approuvée
-- et activée par le Super Admin avant toute opération de dépôt, de retrait ou de transfert.
-- =====================================================================================================

-- Versions des règles financières (une seule ACTIVE à la fois ; jamais modifiées après approbation).
CREATE TABLE financial_rule_versions (
    id                              BIGINT AUTO_INCREMENT PRIMARY KEY,
    version                         INT           NOT NULL,
    status                          VARCHAR(20)   NOT NULL,   -- DRAFT / PENDING_APPROVAL / APPROVED / ACTIVE / REJECTED / SUPERSEDED
    -- Constantes fixées par l'instruction (affichées, non modifiables) :
    deposit_commission_percent      DECIMAL(7,4)  NOT NULL DEFAULT 0,      -- CP = 0 sur un dépôt
    withdrawal_deduction_percent    DECIMAL(7,4)  NOT NULL DEFAULT 1,      -- 1/100 × SD (SD avant l'opération)
    transfer_commission_percent     DECIMAL(7,4)  NOT NULL DEFAULT 1.5,    -- CP = 1,5/100 × MT
    -- Paramètres administrables par le Super Admin (p ∈ {5 ; 4 ; 3,5}) :
    transfer_rate_client            DECIMAL(7,4)  NULL,                    -- particulier en mode client
    transfer_rate_supplier          DECIMAL(7,4)  NULL,                    -- particulier en mode fournisseur
    business_transfer_mode          VARCHAR(10)   NOT NULL DEFAULT 'NOT_SET', -- NOT_SET / DISABLED / RATE
    transfer_rate_business          DECIMAL(7,4)  NULL,
    transfer_condition_confirmed    BOOLEAN       NOT NULL DEFAULT FALSE,  -- condition de non-découvert confirmée
    rounding_mode                   VARCHAR(10)   NULL,                    -- arrondi au FCFA entier : HALF_UP / DOWN / UP
    notes                           VARCHAR(2000) NULL,
    previous_version_id             BIGINT        NULL,
    created_by                      BIGINT        NULL,
    created_at                      DATETIME(6)   NOT NULL,
    submitted_at                    DATETIME(6)   NULL,
    approved_by                     BIGINT        NULL,
    approved_at                     DATETIME(6)   NULL,
    activated_by                    BIGINT        NULL,
    activated_at                    DATETIME(6)   NULL,
    rejected_by                     BIGINT        NULL,
    rejected_at                     DATETIME(6)   NULL,
    rejection_reason                VARCHAR(500)  NULL,
    superseded_at                   DATETIME(6)   NULL,
    updated_at                      DATETIME(6)   NOT NULL,
    row_version                     BIGINT        NOT NULL DEFAULT 0,
    CONSTRAINT uk_frv_version UNIQUE (version),
    INDEX idx_frv_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Historique (append-only) de chaque action sur une version : création, modification de paramètre, soumission,
-- approbation, refus, activation, remplacement.
CREATE TABLE financial_rule_events (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    version_id     BIGINT        NOT NULL,
    action         VARCHAR(30)   NOT NULL,
    actor_user_id  BIGINT        NULL,
    from_status    VARCHAR(20)   NULL,
    to_status      VARCHAR(20)   NULL,
    details        VARCHAR(4000) NULL,     -- paramètres modifiés : ancien → nouveau
    created_at     DATETIME(6)   NOT NULL,
    CONSTRAINT fk_fre_version FOREIGN KEY (version_id) REFERENCES financial_rule_versions (id),
    INDEX idx_fre_version (version_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER trg_fre_no_update BEFORE UPDATE ON financial_rule_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'financial_rule_events is append-only';
CREATE TRIGGER trg_fre_no_delete BEFORE DELETE ON financial_rule_events
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'financial_rule_events is append-only';

-- État réel par utilisateur : frais SASPAY non recouvrés (SP = SD - uncovered_saspay_fees).
CREATE TABLE user_financial_states (
    user_id                BIGINT       PRIMARY KEY,
    uncovered_saspay_fees  BIGINT       NOT NULL DEFAULT 0,
    updated_at             DATETIME(6)  NOT NULL,
    CONSTRAINT fk_ufs_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Journal financier (append-only, non modifiable) : une ligne par opération ou étape d'opération.
CREATE TABLE financial_operations (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    operation_type      VARCHAR(30)   NOT NULL,   -- DEPOSIT / WITHDRAWAL / WITHDRAWAL_SETTLED / WITHDRAWAL_REVERSED / TRANSFER / TRANSACTION_PAYMENT_FEE
    scenario            VARCHAR(30)   NULL,       -- WITHDRAWAL : B_PARTIAL / C_TOTAL
    rule_version_id     BIGINT        NULL,
    reference           VARCHAR(60)   NOT NULL,   -- référence KIFAA de l'opération
    provider_reference  VARCHAR(120)  NULL,       -- référence SASPAY
    user_id             BIGINT        NOT NULL,   -- client / expéditeur
    counterparty_id     BIGINT        NULL,       -- destinataire
    initial_amount      BIGINT        NOT NULL,   -- montant du dépôt / MP / MT
    saspay_fee          BIGINT        NULL,       -- commission SASPAY (réelle pour un dépôt ; estimée pour un retrait)
    real_amount         BIGINT        NULL,       -- MR (retrait)
    transfer_rate       DECIMAL(7,4)  NULL,       -- p (transfert)
    transfer_fee        BIGINT        NULL,       -- p × MT
    deduction_one_pct   BIGINT        NULL,       -- 1/100 × SD (retrait)
    debited_amount      BIGINT        NOT NULL DEFAULT 0,
    credited_amount     BIGINT        NOT NULL DEFAULT 0,
    kifaa_commission    BIGINT        NOT NULL DEFAULT 0,   -- CP
    unallocated_fee     BIGINT        NOT NULL DEFAULT 0,   -- transfert : p × MT - CP (affectation à valider)
    sd_before           BIGINT        NOT NULL,
    sd_after            BIGINT        NOT NULL,
    sp_before           BIGINT        NOT NULL,
    sp_formula          BIGINT        NULL,       -- SP calculé par la formule (retrait : SP - MR)
    sp_after            BIGINT        NOT NULL,
    recipient_sd_before BIGINT        NULL,
    recipient_sd_after  BIGINT        NULL,
    recipient_sp_before BIGINT        NULL,
    recipient_sp_after  BIGINT        NULL,
    sa_after            BIGINT        NULL,       -- SA après l'opération
    status              VARCHAR(20)   NOT NULL,   -- COMPLETED / RESERVED / SETTLED / SETTLED_FEE_MISMATCH / REVERSED
    environment         VARCHAR(10)   NOT NULL,
    created_at          DATETIME(6)   NOT NULL,
    CONSTRAINT uk_fo_step UNIQUE (operation_type, reference),
    INDEX idx_fo_user (user_id, created_at),
    INDEX idx_fo_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TRIGGER trg_fo_no_update BEFORE UPDATE ON financial_operations
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'financial_operations is append-only';
CREATE TRIGGER trg_fo_no_delete BEFORE DELETE ON financial_operations
FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'financial_operations is append-only';

-- Retraits : montants du nouveau calcul (MR, déduction de 1 %, débit de SD, CP, frais SASPAY réels).
ALTER TABLE payouts
    ADD COLUMN real_amount        BIGINT      NULL AFTER fee,
    ADD COLUMN debited_amount     BIGINT      NULL AFTER real_amount,
    ADD COLUMN kifaa_commission   BIGINT      NULL AFTER debited_amount,
    ADD COLUMN actual_saspay_fee  BIGINT      NULL AFTER kifaa_commission,
    ADD COLUMN rule_version_id    BIGINT      NULL AFTER actual_saspay_fee;

-- Transferts : la version des règles financières remplace la règle de commission « TRANSFER_BY_* ».
ALTER TABLE transfers
    MODIFY commission_rule_id BIGINT NULL,
    ADD COLUMN kifaa_commission BIGINT NULL AFTER recipient_fee,
    ADD COLUMN rule_version_id  BIGINT NULL AFTER commission_rule_id;

-- Paiements : provider_cost reçoit désormais la commission SASPAY réellement appliquée (notification).
-- (colonne créée en V17 ; plus aucune estimation à partir d'une règle de frais.)

-- Anciennes règles remplacées (conservées pour l'historique, plus jamais lues par les opérations) :
UPDATE fee_rules SET status = 'RETIRED' WHERE status IN ('ACTIVE', 'PENDING_VALIDATION');
UPDATE commission_rules SET status = 'RETIRED' WHERE category LIKE 'TRANSFER\_BY\_%' AND status IN ('ACTIVE', 'PENDING_VALIDATION');

-- Version 1 : intégrée EN ATTENTE, incomplète (correspondance type d'utilisateur → p, configuration « Entreprise »,
-- confirmation de la condition de non-découvert et mode d'arrondi à définir par le Super Admin).
INSERT INTO financial_rule_versions (version, status, deposit_commission_percent, withdrawal_deduction_percent,
    transfer_commission_percent, business_transfer_mode, transfer_condition_confirmed, notes, created_at, submitted_at, updated_at)
VALUES (1, 'PENDING_APPROVAL', 0, 1, 1.5, 'NOT_SET', FALSE,
    'Règles de l''instruction technique du 9 déc. 2026, intégrées en attente. À compléter avant approbation : taux p par type d''utilisateur (5 % / 4 % / 3,5 %), configuration Entreprise, confirmation de la condition de transfert (refus si SPf - (MT + p×MT) ≤ 0), mode d''arrondi.',
    UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6));
INSERT INTO financial_rule_events (version_id, action, from_status, to_status, details, created_at)
SELECT id, 'SEEDED', NULL, 'PENDING_APPROVAL', 'Intégration initiale des nouvelles règles (en attente d''approbation)', UTC_TIMESTAMP(6)
FROM financial_rule_versions WHERE version = 1;

-- Lecture du solde réel SP réservée à l'administration autorisée.
INSERT INTO permissions (code, description) VALUES
 ('FINANCE_REAL_BALANCE_READ', 'Voir le solde réel après frais SASPAY (SP) des comptes');
INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r JOIN permissions p ON p.code = 'FINANCE_REAL_BALANCE_READ' WHERE r.code = 'SUPER_ADMIN';
