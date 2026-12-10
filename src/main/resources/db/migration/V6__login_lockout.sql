-- Verrouillage progressif de la connexion :
-- après N échecs, blocage temporaire (paliers configurables, ex. 10 puis 20 minutes) ;
-- au palier suivant, compte bloqué jusqu'au déblocage par le service client.
ALTER TABLE users
    ADD COLUMN login_lockouts   INT         NOT NULL DEFAULT 0 AFTER locked_until,
    ADD COLUMN login_blocked_at DATETIME(6) NULL AFTER login_lockouts;
