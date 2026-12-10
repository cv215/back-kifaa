-- Photo de profil choisie par l'utilisateur (distincte des pièces KYC), stockée chiffrée dans le stockage objet.
ALTER TABLE user_profiles
    ADD COLUMN avatar_key          VARCHAR(255) NULL,
    ADD COLUMN avatar_content_type VARCHAR(50)  NULL,
    ADD COLUMN avatar_updated_at   DATETIME(6)  NULL;
