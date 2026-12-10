-- L'association JPA User.roles (@ManyToMany) n'insère que (user_id, role_id) :
-- sans valeur par défaut, toute attribution de rôle échouait (« Field 'assigned_at' doesn't have a default value »),
-- ce qui empêchait la création du super administrateur au démarrage et les inscriptions.
ALTER TABLE user_roles
    MODIFY assigned_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6);
