-- Surveillance de la santé de l'application : un relevé par contrôle (chaque minute) et les incidents détectés.
CREATE TABLE health_samples (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    checked_at  DATETIME(6)  NOT NULL,
    overall     VARCHAR(12)  NOT NULL,          -- UP / DEGRADED / DOWN
    components  VARCHAR(1000) NOT NULL,         -- {"DATABASE":"UP",...}
    db_ms       INT          NULL,
    errors      INT          NOT NULL DEFAULT 0, -- erreurs serveur depuis le contrôle précédent
    heap_pct    INT          NULL,
    cpu_pct     INT          NULL,
    INDEX idx_health_samples_at (checked_at)
);

CREATE TABLE system_incidents (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    component       VARCHAR(40)  NOT NULL,
    severity        VARCHAR(12)  NOT NULL,      -- WARNING / CRITICAL
    title           VARCHAR(200) NOT NULL,
    detail          TEXT         NULL,
    started_at      DATETIME(6)  NOT NULL,
    last_seen_at    DATETIME(6)  NOT NULL,
    resolved_at     DATETIME(6)  NULL,
    checks          INT          NOT NULL DEFAULT 1,
    acknowledged_by BIGINT       NULL,
    acknowledged_at DATETIME(6)  NULL,
    INDEX idx_incidents_open (resolved_at),
    INDEX idx_incidents_started (started_at)
);
