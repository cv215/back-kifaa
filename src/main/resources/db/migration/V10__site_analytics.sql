-- KIFAA V10 : mesure d'audience du site (pages vues), anonyme.
-- Aucune adresse IP ni donnée personnelle : le visiteur est un identifiant aléatoire du navigateur, haché.
-- Pays / ville : uniquement si le serveur est derrière un proxy qui les fournit (ex. Cloudflare), sinon NULL.

CREATE TABLE site_visits (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    visited_at     DATETIME(6)  NOT NULL,
    visit_day      DATE         NOT NULL,            -- jour civil, fuseau Afrique centrale
    visitor_hash   CHAR(64)     NOT NULL,            -- SHA-256 de l'identifiant aléatoire du navigateur
    new_session    BOOLEAN      NOT NULL,            -- première page après 30 min d'inactivité
    new_visitor    BOOLEAN      NOT NULL,            -- tout premier passage de ce navigateur
    path           VARCHAR(160) NOT NULL,            -- page, identifiants remplacés par :id
    referrer_host  VARCHAR(120) NULL,                -- site d'origine (hors KIFAA), début de visite seulement
    device         VARCHAR(10)  NOT NULL,            -- MOBILE / TABLET / DESKTOP
    language       VARCHAR(5)   NULL,
    country        VARCHAR(2)   NULL,
    city           VARCHAR(100) NULL,
    authenticated  BOOLEAN      NOT NULL DEFAULT FALSE,
    INDEX idx_visits_day (visit_day),
    INDEX idx_visits_visitor (visitor_hash, visited_at),
    INDEX idx_visits_at (visited_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
