package com.kifaa.finance.web;

import com.kifaa.finance.domain.FinancialRuleVersion;
import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialRuleService;
import com.kifaa.finance.service.FinancialRuleService.Event;
import com.kifaa.finance.service.FinancialRuleService.Parameters;
import com.kifaa.identityaccess.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * « Configuration financière et règles de transactions » : versions des règles du moteur financier, cycle
 * DRAFT → PENDING_APPROVAL → APPROVED → ACTIVE (→ SUPERSEDED) ou REJECTED, historique, journal financier et soldes
 * réservés. Toute écriture (création, modification, soumission, approbation, rejet, activation) est réservée au
 * Super Admin ; rien ne s'active automatiquement.
 */
@RestController
@RequestMapping("/api/v1/admin/finance")
@Tag(name = "Admin - Financial rules")
public class FinancialRulesController {

    public record ParametersRequest(BigDecimal transferRateClient, BigDecimal transferRateSupplier, String businessTransferMode,
                                    BigDecimal transferRateBusiness, Boolean transferConditionConfirmed, String roundingMode,
                                    @Size(max = 2000) String notes) {
    }

    public record AdjustRequest(@NotBlank String direction, @jakarta.validation.constraints.Positive long amount,
                                @NotBlank @Size(max = 400) String reason) {
    }

    public record RejectRequest(@NotBlank @Size(max = 1000) String reason) {
    }

    public record VersionView(Long id, int version, String status, BigDecimal depositCommissionPercent,
                              BigDecimal withdrawalDeductionPercent, BigDecimal transferCommissionPercent,
                              BigDecimal transferRateClient, BigDecimal transferRateSupplier, String businessTransferMode,
                              BigDecimal transferRateBusiness, boolean transferConditionConfirmed, String roundingMode,
                              String notes, Long previousVersionId, List<String> missing, boolean editable,
                              Long createdBy, Instant createdAt, Instant submittedAt, Long approvedBy, Instant approvedAt,
                              Long activatedBy, Instant activatedAt, Long rejectedBy, Instant rejectedAt,
                              String rejectionReason, Instant supersededAt, Instant updatedAt) {
        static VersionView of(FinancialRuleVersion v) {
            return new VersionView(v.getId(), v.getVersion(), v.getStatus(), v.getDepositCommissionPercent(),
                    v.getWithdrawalDeductionPercent(), v.getTransferCommissionPercent(), v.getTransferRateClient(),
                    v.getTransferRateSupplier(), v.getBusinessTransferMode(), v.getTransferRateBusiness(),
                    v.isTransferConditionConfirmed(), v.getRoundingMode(), v.getNotes(), v.getPreviousVersionId(),
                    v.missingRequirements(), v.editable(), v.getCreatedBy(), v.getCreatedAt(), v.getSubmittedAt(),
                    v.getApprovedBy(), v.getApprovedAt(), v.getActivatedBy(), v.getActivatedAt(), v.getRejectedBy(),
                    v.getRejectedAt(), v.getRejectionReason(), v.getSupersededAt(), v.getUpdatedAt());
        }
    }

    private final FinancialRuleService rules;
    private final FinancialEngine engine;
    private final com.kifaa.finance.service.BalanceAdjustmentService adjustments;
    private final com.kifaa.notification.UserNotifier notifier;

    public FinancialRulesController(FinancialRuleService rules, FinancialEngine engine,
                                    com.kifaa.finance.service.BalanceAdjustmentService adjustments,
                                    com.kifaa.notification.UserNotifier notifier) {
        this.rules = rules;
        this.engine = engine;
        this.adjustments = adjustments;
        this.notifier = notifier;
    }

    // ---------- Lecture (règles non confidentielles : administrateurs de la configuration) ----------

    @GetMapping("/rules")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasAuthority('CONFIG_APPROVE') or hasAuthority('AUDIT_READ')")
    public List<VersionView> versions() {
        return rules.all().stream().map(VersionView::of).toList();
    }

    @GetMapping("/rules/history")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasAuthority('CONFIG_APPROVE') or hasAuthority('AUDIT_READ')")
    public List<Event> history() {
        return rules.history();
    }

    // ---------- Écriture : Super Admin uniquement ----------

    @PostMapping("/rules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView createDraft() {
        return VersionView.of(rules.createDraft(CurrentUser.id()));
    }

    @PutMapping("/rules/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView update(@PathVariable Long id, @Valid @RequestBody ParametersRequest r) {
        return VersionView.of(rules.update(CurrentUser.id(), id, new Parameters(r.transferRateClient(), r.transferRateSupplier(),
                r.businessTransferMode(), r.transferRateBusiness(), Boolean.TRUE.equals(r.transferConditionConfirmed()),
                r.roundingMode(), r.notes())));
    }

    @PostMapping("/rules/{id}/submit")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView submit(@PathVariable Long id) {
        return VersionView.of(rules.submit(CurrentUser.id(), id));
    }

    @PostMapping("/rules/{id}/approve")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView approve(@PathVariable Long id) {
        return VersionView.of(rules.approve(CurrentUser.id(), id));
    }

    @PostMapping("/rules/{id}/reject")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView reject(@PathVariable Long id, @Valid @RequestBody RejectRequest r) {
        return VersionView.of(rules.reject(CurrentUser.id(), id, r.reason()));
    }

    @PostMapping("/rules/{id}/activate")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public VersionView activate(@PathVariable Long id) {
        return VersionView.of(rules.activate(CurrentUser.id(), id));
    }

    // ---------- Données réservées ----------

    /** SA : solde administratif (commissions KIFAA), Super Admin uniquement. */
    @GetMapping("/administrative-balance")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, Long> administrativeBalance() {
        return Map.of("sa", engine.administrativeBalance());
    }

    /** Argent total détenu pour les utilisateurs, fonds chez le prestataire et bénéfices de KIFAA : Super Admin uniquement. */
    @GetMapping("/overview")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, Object> overview() {
        java.time.ZoneId zone = java.time.ZoneId.of("Africa/Douala");
        java.time.LocalDate today = java.time.LocalDate.now(zone);
        return engine.platformOverview(today.atStartOfDay(zone).toInstant(), today.withDayOfMonth(1).atStartOfDay(zone).toInstant());
    }

    /** Journal financier immuable (SD/SP avant-après, CP, commissions SasPay…) : Super Admin uniquement. */
    @GetMapping("/operations")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<Map<String, Object>> operations(@RequestParam(required = false) Long userId,
                                                @RequestParam(defaultValue = "100") int limit) {
        return engine.operations(userId, limit);
    }

    /** SD et SP d'un compte : SP n'est jamais renvoyé au client, seulement aux administrateurs autorisés. */
    @GetMapping("/users/{userId}/balances")
    @PreAuthorize("hasAuthority('FINANCE_REAL_BALANCE_READ')")
    public Map<String, Object> balances(@PathVariable Long userId) {
        var b = engine.balances(userId);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sd", b.sd());
        m.put("sp", b.sp());
        m.put("uncoveredProviderFees", b.uncoveredProviderFees());
        return m;
    }

    // ---------- Crédit / débit manuel d'un compte (Super Admin uniquement) ----------

    /** Solde disponible d'un compte, pour le formulaire d'ajustement. */
    @GetMapping("/users/{userId}/wallet")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, Object> wallet(@PathVariable Long userId) {
        var b = engine.balances(userId);
        return Map.of("available", b.sd());
    }

    /**
     * Crédite ou débite le solde disponible d'un client (motif obligatoire, en-tête Idempotency-Key : un double envoi
     * ne produit qu'un seul mouvement). Le client est notifié.
     */
    @PostMapping("/users/{userId}/adjust")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, Object> adjust(@PathVariable Long userId,
                                      @org.springframework.web.bind.annotation.RequestHeader("Idempotency-Key") String key,
                                      @Valid @RequestBody AdjustRequest r) {
        var a = adjustments.adjust(CurrentUser.id(), userId, r.direction(), r.amount(), r.reason(), key);
        if (!a.alreadyDone()) {
            boolean credit = a.direction().equals("ADMIN_CREDIT");
            String amount = String.format(java.util.Locale.FRANCE, "%,d FCFA", a.amount()).replace('\u00a0', ' ').replace('\u202f', ' ');
            String body = (credit ? "Votre compte KIFAA a été crédité de " : "Votre compte KIFAA a été débité de ") + amount
                    + " (référence " + a.reference() + "). Motif : " + r.reason().trim() + ". Nouveau solde disponible : "
                    + String.format(java.util.Locale.FRANCE, "%,d FCFA", a.sdAfter()).replace('\u00a0', ' ').replace('\u202f', ' ') + ".";
            notifier.notifyAt("/app/wallet", userId, credit ? "Compte crédité" : "Compte débité", body);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reference", a.reference());
        m.put("type", a.direction());
        m.put("amount", a.amount());
        m.put("availableBefore", a.sdBefore());
        m.put("availableAfter", a.sdAfter());
        m.put("alreadyDone", a.alreadyDone());
        return m;
    }

    /** Historique des ajustements manuels (tous comptes, ou un compte). */
    @GetMapping("/adjustments")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<Map<String, Object>> adjustmentsHistory(@RequestParam(required = false) Long userId,
                                                        @RequestParam(defaultValue = "50") int limit) {
        return adjustments.recent(userId, limit);
    }
}
