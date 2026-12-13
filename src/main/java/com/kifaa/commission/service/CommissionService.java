package com.kifaa.commission.service;

import com.kifaa.adminconfig.service.ConfigChangeHandler;
import com.kifaa.commission.domain.CommissionCalculation;
import com.kifaa.commission.domain.CommissionCalculator;
import com.kifaa.commission.domain.CommissionCalculator.CommissionResult;
import com.kifaa.commission.domain.CommissionRule;
import com.kifaa.commission.repository.CommissionCalculationRepository;
import com.kifaa.commission.repository.CommissionRuleRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CommissionService implements ConfigChangeHandler {

    public static final String CHANGE_TYPE = "ACTIVATE_COMMISSION_RULE";
    public static final Set<String> CATEGORIES = Set.of("PURCHASE_BY_CLIENT", "PURCHASE_BY_SUPPLIER",
            "PURCHASE_BY_INDIVIDUAL", "SERVICE_SALE");

    /** Les transferts relèvent désormais exclusivement des règles financières (moteur financier, Super Admin). */
    static void refuseTransferCategory(String category) {
        if (category != null && category.startsWith("TRANSFER_")) {
            throw BusinessException.unprocessable("TRANSFER_RULES_REPLACED",
                    "Transfer commissions are defined by the financial rules (Super Admin configuration)");
        }
    }
    private static final Set<String> ROUNDING = Set.of("UP", "DOWN", "CEILING", "FLOOR", "HALF_UP", "HALF_DOWN", "HALF_EVEN");

    public record Quote(CommissionRule rule, CommissionResult result) {
    }

    private final CommissionRuleRepository rules;
    private final CommissionCalculationRepository calculations;
    private final AuditService audit;
    private final Clock clock;
    private final JdbcTemplate jdbc;

    public CommissionService(CommissionRuleRepository rules, CommissionCalculationRepository calculations,
                             AuditService audit, Clock clock, JdbcTemplate jdbc) {
        this.rules = rules;
        this.calculations = calculations;
        this.audit = audit;
        this.clock = clock;
        this.jdbc = jdbc;
    }

    /** Calcul avec la règle ACTIVE de la catégorie. Refus explicite si aucune règle validée. */
    @Transactional(readOnly = true)
    public Quote quote(String category, long amount) {
        refuseTransferCategory(category);
        CommissionRule rule = rules.findFirstByCategoryAndStatus(category, CommissionRule.Status.ACTIVE.name())
                .orElseThrow(() -> BusinessException.unprocessable("COMMISSION_RULE_NOT_VALIDATED",
                        "No validated commission rule for category " + category));
        return new Quote(rule, CommissionCalculator.calculate(amount, rule.snapshot()));
    }

    /**
     * Comme {@link #quote(String, long)}, avec le tarif « documents non validés » : la part du client (payeur) ou du
     * fournisseur (bénéficiaire) est portée au taux minimal donné ; null = part normale.
     */
    @Transactional(readOnly = true)
    public Quote quote(String category, long amount, BigDecimal clientMinRate, BigDecimal supplierMinRate) {
        Quote q = quote(category, amount);
        if (clientMinRate == null && supplierMinRate == null) {
            return q;
        }
        return new Quote(q.rule(), CommissionCalculator.withMinimumRates(q.result(), clientMinRate, supplierMinRate,
                q.rule().snapshot().roundingMode()));
    }

    @Transactional
    public CommissionCalculation record(Quote q, String subjectType, String subjectRef) {
        return calculations.save(new CommissionCalculation(q.rule(), q.result(), subjectType, subjectRef, Instant.now(clock)));
    }

    @Transactional(readOnly = true)
    public List<CommissionRule> all() {
        return rules.findAllByOrderByCategoryAscRuleVersionDesc();
    }

    /** Nouvelle version en attente de validation. Elle ne s'applique qu'après double approbation. */
    @Transactional
    public CommissionRule createDraft(Long actorId, String category, String labelFr, String labelEn, BigDecimal rate,
                                      BigDecimal payerShare, BigDecimal payeeShare, String roundingMode, String note) {
        if (!CATEGORIES.contains(category)) {
            throw BusinessException.badRequest("UNKNOWN_CATEGORY", "Unknown category");
        }
        if (rate.signum() < 0 || rate.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw BusinessException.badRequest("INVALID_RATE", "Rate must be between 0 and 100");
        }
        if (payerShare == null || payeeShare == null || payerShare.signum() < 0 || payeeShare.signum() < 0
                || payerShare.add(payeeShare).compareTo(BigDecimal.valueOf(100)) != 0) {
            throw BusinessException.badRequest("COMMISSION_SPLIT_INVALID", "Shares are required and must total 100%");
        }
        if (roundingMode != null && !ROUNDING.contains(roundingMode)) {
            throw BusinessException.badRequest("INVALID_ROUNDING_MODE", "Unknown rounding mode");
        }
        CommissionRule r = rules.save(new CommissionRule(category, labelFr, labelEn, rules.maxVersion(category) + 1, rate,
                payerShare, payeeShare, roundingMode, note, actorId, Instant.now(clock)));
        audit.log(actorId, "COMMISSION_RULE_DRAFTED", "CommissionRule", r.getId(),
                category + " v" + r.getRuleVersion() + " rate=" + rate);
        return r;
    }

    // ---------- ConfigChangeHandler ----------

    @Override
    public String changeType() {
        return CHANGE_TYPE;
    }

    @Override
    public String describe(Long ruleId) {
        CommissionRule r = rules.findById(ruleId).orElseThrow(() -> BusinessException.notFound("RULE_NOT_FOUND", "Not found"));
        refuseTransferCategory(r.getCategory());
        if (!CommissionRule.Status.PENDING_VALIDATION.name().equals(r.getStatus())) {
            throw BusinessException.conflict("RULE_NOT_PENDING", "Only a pending rule can be activated");
        }
        if (r.getPayerSharePct() == null || r.getPayeeSharePct() == null) {
            throw BusinessException.unprocessable("COMMISSION_SPLIT_NOT_DEFINED",
                    "This rule has no split defined: create a new version with the validated split");
        }
        return "Activate " + r.getCategory() + " v" + r.getRuleVersion() + " rate=" + r.getRatePercent() + "% split="
                + r.getPayerSharePct() + "/" + r.getPayeeSharePct() + " rounding=" + r.getRoundingMode();
    }

    @Override
    public void apply(Long ruleId, Long approverId) {
        describe(ruleId);
        CommissionRule r = rules.findById(ruleId).orElseThrow();
        refuseTransferCategory(r.getCategory());
        Instant now = Instant.now(clock);
        rules.findFirstByCategoryAndStatus(r.getCategory(), CommissionRule.Status.ACTIVE.name()).ifPresent(old -> old.retire(now));
        r.activate(approverId, now);
    }

    @Override
    @Transactional
    public String activateNow(Long ruleId, Long actorId) {
        CommissionRule r = rules.findById(ruleId).orElseThrow(() -> BusinessException.notFound("RULE_NOT_FOUND", "Not found"));
        refuseTransferCategory(r.getCategory());
        if (r.isActive()) {
            throw BusinessException.conflict("RULE_ALREADY_ACTIVE", "This rule is already active");
        }
        if (r.getPayerSharePct() == null || r.getPayeeSharePct() == null) {
            throw BusinessException.unprocessable("COMMISSION_SPLIT_NOT_DEFINED",
                    "This rule has no split defined: create a new version with the validated split");
        }
        Instant now = Instant.now(clock);
        rules.findFirstByCategoryAndStatus(r.getCategory(), CommissionRule.Status.ACTIVE.name()).ifPresent(old -> old.retire(now));
        r.activate(actorId, now);
        return r.getCategory() + " v" + r.getRuleVersion() + " rate=" + r.getRatePercent() + "% split="
                + r.getPayerSharePct() + "/" + r.getPayeeSharePct();
    }

    @Override
    @Transactional
    public String deactivate(Long ruleId, Long actorId) {
        CommissionRule r = rules.findById(ruleId).orElseThrow(() -> BusinessException.notFound("RULE_NOT_FOUND", "Not found"));
        if (CommissionRule.Status.RETIRED.name().equals(r.getStatus())) {
            throw BusinessException.conflict("RULE_NOT_ACTIVE", "This rule is already blocked");
        }
        boolean wasActive = r.isActive();
        r.retire(Instant.now(clock)); // règle active désactivée, ou version en attente bloquée (réactivable plus tard)
        return r.getCategory() + " v" + r.getRuleVersion() + (wasActive ? " deactivated" : " blocked (was pending)");
    }

    /**
     * Suppression définitive, réservée aux règles qui n'ont jamais servi : une règle déjà appliquée à une transaction,
     * un transfert ou un calcul reste en base (preuve comptable) ; il faut alors la désactiver.
     * Une règle active doit d'abord être désactivée.
     */
    @Override
    @Transactional
    public String delete(Long ruleId, Long actorId) {
        CommissionRule r = rules.findById(ruleId).orElseThrow(() -> BusinessException.notFound("RULE_NOT_FOUND", "Not found"));
        if (r.isActive()) {
            throw BusinessException.conflict("RULE_DELETE_ACTIVE", "Deactivate this rule before deleting it");
        }
        long uses = count("SELECT COUNT(*) FROM commission_calculations WHERE rule_id = ?", ruleId)
                + count("SELECT COUNT(*) FROM transaction_terms_versions WHERE commission_rule_id = ?", ruleId)
                + count("SELECT COUNT(*) FROM transfers WHERE commission_rule_id = ?", ruleId);
        if (uses > 0) {
            throw BusinessException.conflict("RULE_IN_USE", "This rule was already applied and must be kept: deactivate it instead")
                    .withDetail("uses", String.valueOf(uses));
        }
        String summary = r.getCategory() + " v" + r.getRuleVersion() + " rate=" + r.getRatePercent() + "% (" + r.getStatus() + ") deleted";
        rules.delete(r);
        rules.flush();
        return summary;
    }

    private long count(String sql, Long id) {
        Long n = jdbc.queryForObject(sql, Long.class, id);
        return n == null ? 0 : n;
    }

    static RoundingMode parse(String m) {
        return m == null ? null : RoundingMode.valueOf(m);
    }
}
