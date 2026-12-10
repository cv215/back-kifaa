package com.kifaa.adminconfig.web;

import com.kifaa.commission.domain.CommissionRule;
import com.kifaa.commission.service.CommissionService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.config.KifaaProperties;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Informations publiques du site (tarifs réels issus des règles validées, simulateur de frais). */
@RestController
@RequestMapping("/api/v1/public")
@Tag(name = "Public")
public class PublicController {

    public record SimulateRequest(@NotBlank String category, @Positive @Max(100_000_000_000L) long amount) {
    }

    public record RuleView(String category, String labelFr, String labelEn, int version, BigDecimal ratePercent,
                           BigDecimal payerSharePct, BigDecimal payeeSharePct, String status) {
    }

    private final CommissionService commissions;
    private final AppEnvironment env;
    private final KifaaProperties props;
    private final com.kifaa.finance.service.FinancialRuleService financialRules;

    public PublicController(CommissionService commissions, AppEnvironment env, KifaaProperties props,
                            com.kifaa.finance.service.FinancialRuleService financialRules) {
        this.financialRules = financialRules;
        this.commissions = commissions;
        this.env = env;
        this.props = props;
    }

    @GetMapping("/config")
    public Map<String, Object> config() {
        return Map.of("environment", env.financial(), "sandbox", env.isSandbox(), "currency", "XAF",
                "securityWindowHours", props.transaction().securityWindowHours(), "languages", List.of("fr", "en"));
    }

    /**
     * Une ligne par catégorie, reflet immédiat de la console : la règle active si elle existe, sinon la dernière version
     * en attente (affichée comme « à confirmer », jamais comme définitive). Une catégorie désactivée n'apparaît plus.
     */
    @GetMapping("/commission-rules")
    public List<RuleView> rules() {
        java.util.Map<String, CommissionRule> shown = new java.util.LinkedHashMap<>();
        for (CommissionRule r : commissions.all()) { // trié par catégorie puis version décroissante
            if (CommissionRule.Status.RETIRED.name().equals(r.getStatus()) || r.getCategory().startsWith("TRANSFER_")) {
                continue;
            }
            CommissionRule cur = shown.get(r.getCategory());
            if (cur == null || (r.isActive() && !cur.isActive())) {
                shown.put(r.getCategory(), r);
            }
        }
        return shown.values().stream()
                .map(r -> new RuleView(r.getCategory(), r.getLabelFr(), r.getLabelEn(), r.getRuleVersion(),
                        r.getRatePercent(), r.getPayerSharePct(), r.getPayeeSharePct(), r.getStatus()))
                .toList();
    }

    /**
     * Règles financières en vigueur pour le public (dépôt, retrait, transfert) : uniquement la version ACTIVE approuvée
     * par le Super Admin, sans aucune donnée interne (ni SP, ni SA, ni CP).
     */
    @GetMapping("/financial-rules")
    public Map<String, Object> financialRules() {
        var active = financialRules.all().stream().filter(v -> "ACTIVE".equals(v.getStatus())).findFirst();
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("active", active.isPresent());
        active.ifPresent(v -> {
            m.put("version", v.getVersion());
            m.put("activatedAt", v.getActivatedAt());
            m.put("depositFeePercent", v.getDepositCommissionPercent());
            m.put("withdrawalDeductionPercent", v.getWithdrawalDeductionPercent());
            m.put("transferRateClient", v.getTransferRateClient());
            m.put("transferRateSupplier", v.getTransferRateSupplier());
            m.put("businessTransferMode", v.getBusinessTransferMode());
            m.put("transferRateBusiness", "RATE".equals(v.getBusinessTransferMode()) ? v.getTransferRateBusiness() : null);
        });
        return m;
    }

    @PostMapping("/fees/simulate")
    public Map<String, Object> simulate(@Valid @RequestBody SimulateRequest r) {
        var q = commissions.quote(r.category(), r.amount());
        var res = q.result();
        return Map.of("category", r.category(), "ruleVersion", q.rule().getRuleVersion(), "ratePercent",
                q.rule().getRatePercent(), "amount", res.baseAmount(), "commissionTotal", res.total(),
                "payerFee", res.payerPart(), "payeeFee", res.payeePart(), "payerTotal", res.payerTotal(),
                "payeeNet", res.payeeNet());
    }
}
