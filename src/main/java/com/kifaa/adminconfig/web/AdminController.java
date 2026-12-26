package com.kifaa.adminconfig.web;

import com.kifaa.adminconfig.domain.ConfigChangeRequest;
import com.kifaa.adminconfig.service.ConfigChangeService;
import com.kifaa.commission.domain.CommissionRule;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.commission.domain.FeeRule;
import com.kifaa.commission.service.CommissionService;
import com.kifaa.commission.service.FeeService;
import com.kifaa.dispute.Dispute;
import com.kifaa.dispute.DisputeRepository;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.kyc.service.KycService;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.payment.service.PaymentService;
import com.kifaa.shared.api.PageResponse;
import com.kifaa.shared.audit.AuditLog;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.transaction.domain.TransactionStatus;
import com.kifaa.transaction.repository.TransactionRepository;
import com.kifaa.transaction.service.TransactionService;
import com.kifaa.transaction.web.TransactionController;
import com.kifaa.transaction.web.TransactionController.DisputeView;
import com.kifaa.transaction.web.TransactionController.TxSummary;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.TreeMap;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin")
@Tag(name = "Admin")
public class AdminController {

    public record CommissionDraftRequest(@NotBlank String category, @NotBlank @Size(max = 255) String labelFr,
                                         @NotBlank @Size(max = 255) String labelEn,
                                         @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal ratePercent,
                                         @NotNull BigDecimal payerSharePct, @NotNull BigDecimal payeeSharePct,
                                         String roundingMode, @Size(max = 500) String note, Boolean activateNow) {
    }

    public record ChangeRequest(@NotBlank String changeType, @NotNull Long targetId) {
    }

    public record DecisionRequest(@NotNull Boolean approve, @Size(max = 500) String comment) {
    }

    public record DisputeDecisionRequest(@NotNull Dispute.DecisionType decisionType, @NotBlank @Size(max = 2000) String reason,
                                         @Min(0) long clientRefund, @Min(0) long supplierAmount, @Min(0) long platformAmount) {
    }

    public record CommissionRuleView(Long id, String category, String labelFr, String labelEn, int version,
                                     BigDecimal ratePercent, BigDecimal payerSharePct, BigDecimal payeeSharePct,
                                     String roundingMode, String status, String note, Instant effectiveFrom,
                                     Instant effectiveTo, Long createdBy, Long approvedBy) {
        static CommissionRuleView of(CommissionRule r) {
            return new CommissionRuleView(r.getId(), r.getCategory(), r.getLabelFr(), r.getLabelEn(), r.getRuleVersion(),
                    r.getRatePercent(), r.getPayerSharePct(), r.getPayeeSharePct(), r.getRoundingMode(), r.getStatus(),
                    r.getNote(), r.getEffectiveFrom(), r.getEffectiveTo(), r.getCreatedBy(), r.getApprovedBy());
        }
    }

    public record FeeRuleView(Long id, String operation, String method, int version, long fixedAmount,
                              BigDecimal ratePercent, Long minAmount, Long maxAmount, String roundingMode, String status,
                              Instant effectiveFrom, Long createdBy, Long approvedBy) {
        static FeeRuleView of(FeeRule r) {
            return new FeeRuleView(r.getId(), r.getOperation(), r.getMethod(), r.getRuleVersion(), r.getFixedAmount(),
                    r.getRatePercent(), r.getMinAmount(), r.getMaxAmount(), r.getRoundingMode(), r.getStatus(),
                    r.getEffectiveFrom(), r.getCreatedBy(), r.getApprovedBy());
        }
    }

    public record ChangeView(Long id, String changeType, Long targetId, String summary, String status, Long requestedBy,
                             Instant requestedAt, Long decidedBy, Instant decidedAt, String decisionComment) {
        static ChangeView of(ConfigChangeRequest c) {
            return new ChangeView(c.getId(), c.getChangeType(), c.getTargetId(), c.getSummary(), c.getStatus(),
                    c.getRequestedBy(), c.getRequestedAt(), c.getDecidedBy(), c.getDecidedAt(), c.getDecisionComment());
        }
    }

    public record AuditView(Long id, Long actorUserId, String action, String entityType, String entityId, String details,
                            String ipAddress, Instant createdAt) {
    }

    private final CommissionService commissions;
    private final FeeService fees;
    private final ConfigChangeService changes;
    private final AuditService audit;
    private final TransactionRepository transactionsRepo;
    private final TransactionService transactions;
    private final TransactionController txController;
    private final DisputeRepository disputes;
    private final UserRepository users;
    private final KycService kyc;
    private final LedgerService ledger;
    private final PaymentService payments;
    private final AppEnvironment env;
    private final com.kifaa.payment.service.SasPayReconciliationService saspayReconciliation;

    public AdminController(CommissionService commissions, FeeService fees, ConfigChangeService changes, AuditService audit,
                           TransactionRepository transactionsRepo, TransactionService transactions,
                           TransactionController txController, DisputeRepository disputes, UserRepository users,
                           KycService kyc, LedgerService ledger, PaymentService payments, AppEnvironment env,
                           com.kifaa.payment.service.SasPayReconciliationService saspayReconciliation) {
        this.saspayReconciliation = saspayReconciliation;
        this.commissions = commissions;
        this.fees = fees;
        this.changes = changes;
        this.audit = audit;
        this.transactionsRepo = transactionsRepo;
        this.transactions = transactions;
        this.txController = txController;
        this.disputes = disputes;
        this.users = users;
        this.kyc = kyc;
        this.ledger = ledger;
        this.payments = payments;
        this.env = env;
    }

    /** Statistiques issues directement des données (aucune valeur fictive). */
    @GetMapping("/dashboard")
    @PreAuthorize("hasAuthority('DASHBOARD_ADMIN')")
    public Map<String, Object> dashboard() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("environment", env.financial());
        m.put("users", users.count());
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Arrays.stream(TransactionStatus.values()).forEach(s -> byStatus.put(s.name(), transactionsRepo.countByStatus(s)));
        m.put("transactionsByStatus", byStatus);
        m.put("pendingVerifications", kyc.countPending());
        m.put("openDisputes", disputes.countByStatus(Dispute.Status.OPEN.name()));
        m.put("pendingConfigChanges", changes.countPending());
        // SA (solde administratif) et soldes internes : visibles uniquement par le Super Admin.
        if (CurrentUser.get().roles().contains(com.kifaa.identityaccess.domain.Role.SUPER_ADMIN)) {
            m.put("platformCommissionBalance", ledger.balanceOf("PLATFORM_COMMISSION:" + env.financial()));
            m.put("providerFeesAbsorbed", ledger.balanceOf("PLATFORM_PROVIDER_FEES:" + env.financial()));
            m.put("transferFeesUnallocated", ledger.balanceOf("PLATFORM_TRANSFER_FEES:" + env.financial()));
        }
        m.put("paymentsToReconcile", payments.needingReconciliation().size());
        m.put("ledgerGlobalImbalance", ledger.globalImbalance());
        Map<String, Long> byType = new LinkedHashMap<>();
        users.countByAccountType().forEach(r -> byType.put(String.valueOf(r[0]), ((Number) r[1]).longValue()));
        m.put("usersByType", byType);
        m.put("trend", trend(TREND_DAYS));
        return m;
    }

    static final int TREND_DAYS = 14;
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Africa/Douala");

    public record TrendPoint(LocalDate date, long transactions, long volume, long signups) {
    }

    /** Activité jour par jour (fuseau Afrique centrale), jours vides compris : nouvelles transactions, montant engagé, inscriptions. */
    private List<TrendPoint> trend(int days) {
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        LocalDate first = today.minusDays(days - 1L);
        Instant since = first.atStartOfDay(BUSINESS_ZONE).toInstant();
        Map<LocalDate, long[]> acc = new TreeMap<>();
        for (int i = 0; i < days; i++) {
            acc.put(first.plusDays(i), new long[3]);
        }
        for (Object[] r : transactionsRepo.activitySince(since)) {
            long[] a = acc.get(LocalDate.ofInstant((Instant) r[0], BUSINESS_ZONE));
            if (a != null) {
                a[0]++;
                a[1] += ((Number) r[1]).longValue();
            }
        }
        for (Instant at : users.signupsSince(since)) {
            long[] a = acc.get(LocalDate.ofInstant(at, BUSINESS_ZONE));
            if (a != null) {
                a[2]++;
            }
        }
        return acc.entrySet().stream().map(e -> new TrendPoint(e.getKey(), e.getValue()[0], e.getValue()[1], e.getValue()[2])).toList();
    }

    // ---------- Commissions et frais ----------

    @GetMapping("/commission-rules")
    @PreAuthorize("hasAuthority('CONFIG_REQUEST') or hasAuthority('CONFIG_APPROVE') or hasAuthority('AUDIT_READ')")
    public List<CommissionRuleView> commissionRules() {
        return commissions.all().stream().map(CommissionRuleView::of).toList();
    }

    @PostMapping("/commission-rules")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('CONFIG_REQUEST')")
    public CommissionRuleView draftCommission(@Valid @RequestBody CommissionDraftRequest r) {
        boolean now = wantsDirect(r.activateNow());
        CommissionRule rule = commissions.createDraft(CurrentUser.id(), r.category(), r.labelFr(), r.labelEn(), r.ratePercent(),
                r.payerSharePct(), r.payeeSharePct(), blankToNull(r.roundingMode()), r.note());
        if (now) {
            changes.activateNow(CommissionService.CHANGE_TYPE, rule.getId(), CurrentUser.id());
            Long id = rule.getId();
            rule = commissions.all().stream().filter(x -> x.getId().equals(id)).findFirst().orElseThrow();
        }
        return CommissionRuleView.of(rule);
    }

    /** Super administrateur : activation immédiate (règle en attente) ou réactivation (règle désactivée), sans seconde approbation. */
    @PostMapping("/commission-rules/{id}/activate")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, String> activateCommission(@PathVariable Long id) {
        return Map.of("summary", changes.activateNow(CommissionService.CHANGE_TYPE, id, CurrentUser.id()));
    }

    @PostMapping("/commission-rules/{id}/deactivate")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, String> deactivateCommission(@PathVariable Long id) {
        return Map.of("summary", changes.deactivate(CommissionService.CHANGE_TYPE, id, CurrentUser.id()));
    }

    /** Super administrateur : supprime une règle de commission jamais appliquée et non active. */
    @DeleteMapping("/commission-rules/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String, String> deleteCommission(@PathVariable Long id) {
        return Map.of("summary", changes.delete(CommissionService.CHANGE_TYPE, id, CurrentUser.id()));
    }

    /** « Enregistrer et activer » n'est permis qu'au super administrateur. */
    private static boolean wantsDirect(Boolean activateNow) {
        if (!Boolean.TRUE.equals(activateNow)) {
            return false;
        }
        if (!CurrentUser.get().roles().contains(com.kifaa.identityaccess.domain.Role.SUPER_ADMIN)) {
            throw BusinessException.forbidden("SUPER_ADMIN_REQUIRED", "Only the super administrator can activate directly");
        }
        return true;
    }

    @GetMapping("/fee-rules")
    @PreAuthorize("hasAuthority('CONFIG_REQUEST') or hasAuthority('CONFIG_APPROVE') or hasAuthority('AUDIT_READ')")
    public List<FeeRuleView> feeRules() {
        return fees.all().stream().map(FeeRuleView::of).toList();
    }

    /** Anciennes règles de frais : remplacées par les règles financières (historique seul, GET ci-dessus). */
    @PostMapping({"/fee-rules", "/fee-rules/{id}/activate", "/fee-rules/{id}/deactivate"})
    @PreAuthorize("hasAuthority('CONFIG_REQUEST') or hasRole('SUPER_ADMIN')")
    public void feeRulesReplaced() {
        throw FeeService.replaced();
    }

    // ---------- Double approbation ----------

    @GetMapping("/config-changes")
    @PreAuthorize("hasAuthority('CONFIG_REQUEST') or hasAuthority('CONFIG_APPROVE')")
    public List<ChangeView> configChanges() {
        return changes.recent().stream().map(ChangeView::of).toList();
    }

    @PostMapping("/config-changes")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('CONFIG_REQUEST')")
    public ChangeView requestChange(@Valid @RequestBody ChangeRequest r) {
        return ChangeView.of(changes.request(r.changeType(), r.targetId(), CurrentUser.id()));
    }

    @PostMapping("/config-changes/{id}/decision")
    @PreAuthorize("hasAuthority('CONFIG_APPROVE')")
    public ChangeView decideChange(@PathVariable Long id, @Valid @RequestBody DecisionRequest r) {
        return ChangeView.of(changes.decide(id, r.approve(), r.comment(), CurrentUser.id()));
    }

    // ---------- Transactions et litiges ----------

    @GetMapping("/transactions")
    @PreAuthorize("hasAuthority('TX_READ_ALL')")
    public PageResponse<TxSummary> transactions(@RequestParam(defaultValue = "0") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        Long me = CurrentUser.id();
        return PageResponse.of(transactionsRepo.findAllByOrderByCreatedAtDesc(PageRequest.of(page, Math.min(size, 100))),
                t -> txController.summary(t, me));
    }

    @GetMapping("/disputes")
    @PreAuthorize("hasAuthority('DISPUTE_MANAGE')")
    public PageResponse<Map<String, Object>> openDisputes(@RequestParam(defaultValue = "0") int page,
                                                          @RequestParam(defaultValue = "20") int size) {
        return PageResponse.of(disputes.findByStatusOrderByCreatedAtAsc(Dispute.Status.OPEN.name(),
                PageRequest.of(page, Math.min(size, 100))), d -> {
            var tx = transactionsRepo.findById(d.getTransactionId()).orElseThrow();
            var terms = transactions.currentTerms(tx);
            Map<String, Object> m = new LinkedHashMap<>();
            DisputeView v = txController.disputeView(d);
            m.put("dispute", v);
            m.put("transactionId", tx.getId());
            m.put("transactionReference", tx.getReference());
            m.put("blockedAmount", terms.getClientTotal());
            m.put("supplierNet", terms.getSupplierNet());
            m.put("commissionTotal", terms.getCommissionTotal());
            return m;
        });
    }

    @PostMapping("/disputes/{id}/decision")
    @PreAuthorize("hasAuthority('DISPUTE_MANAGE')")
    public DisputeView decideDispute(@PathVariable Long id, @Valid @RequestBody DisputeDecisionRequest r) {
        return txController.disputeView(transactions.decideDispute(CurrentUser.id(), id, r.decisionType(), r.reason(),
                r.clientRefund(), r.supplierAmount(), r.platformAmount()));
    }

    // ---------- Finance / rapprochement ----------

    @GetMapping("/reconciliation")
    @PreAuthorize("hasAuthority('FINANCE_READ')")
    public Map<String, Object> reconciliation() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ledgerGlobalImbalance", ledger.globalImbalance());
        m.put("paymentsPendingOrUnknown", payments.needingReconciliation().stream().map(AdminController::reconView).toList());
        m.put("paymentsRecentlyFailed", payments.recentlyFailed().stream().map(AdminController::reconView).toList());
        return m;
    }

    /**
     * Revérifie un paiement auprès du prestataire (SasPay) et applique son statut réel : crédite le compte si l'argent est
     * bien arrivé, même si KIFAA l'avait classé FAILED ou UNKNOWN. Aucun montant n'est saisi : seul le prestataire fait foi.
     */
    @PostMapping("/reconciliation/payments/{reference}/reverify")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('ADMIN')")
    public Map<String, Object> reverifyPayment(@PathVariable String reference) {
        var p = payments.reverify(CurrentUser.id(), reference);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reference", p.getReference());
        m.put("status", p.getStatus());
        m.put("amount", p.getAmount());
        m.put("purpose", p.getPurpose());
        return m;
    }

    /** Encaissements réussis chez SasPay (7 jours) sans paiement KIFAA correspondant, avec les paiements candidats. */
    @GetMapping("/reconciliation/saspay-unmatched")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('ADMIN')")
    public List<Map<String, Object>> saspayUnmatched() {
        return saspayReconciliation.unmatched();
    }

    public record AttachRequest(@NotBlank @Size(max = 64) String saspayTransactionId) {
    }

    /** Rattache une transaction SasPay réussie (relue chez SasPay) à un paiement KIFAA et crédite le compte. */
    @PostMapping("/reconciliation/payments/{reference}/attach")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('ADMIN')")
    public Map<String, Object> attachPayment(@PathVariable String reference, @Valid @RequestBody AttachRequest r) {
        var p = saspayReconciliation.attach(CurrentUser.id(), reference, r.saspayTransactionId().trim());
        return reconView(p);
    }

    // ---------- Audit ----------

    @GetMapping("/audit-logs")
    @PreAuthorize("hasAuthority('AUDIT_READ')")
    public PageResponse<AuditView> auditLogs(@RequestParam(defaultValue = "0") int page,
                                             @RequestParam(defaultValue = "50") int size) {
        return PageResponse.of(audit.list(PageRequest.of(page, Math.min(size, 200))), AdminController::view);
    }

    private static AuditView view(AuditLog a) {
        return new AuditView(a.getId(), a.getActorUserId(), a.getAction(), a.getEntityType(), a.getEntityId(),
                a.getDetails(), a.getIpAddress(), a.getCreatedAt());
    }

    private static Map<String, Object> reconView(com.kifaa.payment.domain.Payment p) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("reference", p.getReference());
        v.put("status", p.getStatus());
        v.put("amount", p.expectedTotal());
        v.put("purpose", p.getPurpose());
        v.put("userId", p.getUserId());
        v.put("provider", p.getProviderCode());
        v.put("failureReason", p.getFailureReason());
        v.put("createdAt", p.getCreatedAt());
        return v;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
