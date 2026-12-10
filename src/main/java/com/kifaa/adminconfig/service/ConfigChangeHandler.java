package com.kifaa.adminconfig.service;

/** Implémenté par les modules qui exposent des paramètres sensibles (commissions, frais...). */
public interface ConfigChangeHandler {

    String changeType();

    /** Résumé lisible de la cible, contrôlé avant création de la demande. */
    String describe(Long targetId);

    /** Appliqué uniquement après approbation par une seconde personne. */
    void apply(Long targetId, Long approverId);

    /** Super administrateur : active tout de suite une règle en attente ou réactive une règle désactivée. Renvoie un résumé. */
    String activateNow(Long targetId, Long actorId);

    /** Super administrateur : désactive une règle active (plus aucune règle active pour ce périmètre). Renvoie un résumé. */
    String deactivate(Long targetId, Long actorId);

    /**
     * Super administrateur : supprime définitivement une règle jamais appliquée et non active. Renvoie un résumé.
     * Par défaut non pris en charge.
     */
    default String delete(Long targetId, Long actorId) {
        throw com.kifaa.shared.error.BusinessException.badRequest("RULE_DELETE_UNSUPPORTED", "Deletion is not supported for this rule type");
    }
}
