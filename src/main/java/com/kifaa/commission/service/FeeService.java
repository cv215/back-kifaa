package com.kifaa.commission.service;

import com.kifaa.adminconfig.service.ConfigChangeHandler;
import com.kifaa.commission.domain.FeeRule;
import com.kifaa.commission.repository.FeeRuleRepository;
import com.kifaa.shared.error.BusinessException;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Anciennes règles de frais de dépôt et de retrait : REMPLACÉES par le moteur financier (règles financières versionnées,
 * approuvées et activées par le Super Admin). Elles ne sont plus appliquées à aucune opération ; leur historique reste
 * consultable. Toute création, approbation ou activation est refusée (pas de double système).
 */
@Service
public class FeeService implements ConfigChangeHandler {

    public static final String CHANGE_TYPE = "ACTIVATE_FEE_RULE";

    private final FeeRuleRepository rules;

    public FeeService(FeeRuleRepository rules) {
        this.rules = rules;
    }

    /** Historique en lecture seule. */
    @Transactional(readOnly = true)
    public List<FeeRule> all() {
        return rules.findAllByOrderByOperationAscMethodAscRuleVersionDesc();
    }

    public static BusinessException replaced() {
        return BusinessException.unprocessable("FEE_RULES_REPLACED",
                "Deposit and withdrawal fee rules are replaced by the financial rules (Super Admin configuration)");
    }

    @Override
    public String changeType() {
        return CHANGE_TYPE;
    }

    @Override
    public String describe(Long id) {
        throw replaced();
    }

    @Override
    public void apply(Long id, Long approverId) {
        throw replaced();
    }

    @Override
    public String activateNow(Long id, Long actorId) {
        throw replaced();
    }

    @Override
    public String deactivate(Long id, Long actorId) {
        throw replaced();
    }
}
