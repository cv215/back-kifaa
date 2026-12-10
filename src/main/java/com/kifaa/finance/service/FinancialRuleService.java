package com.kifaa.finance.service;

import com.kifaa.finance.domain.FinancialFormulas;
import com.kifaa.finance.domain.FinancialRuleVersion;
import com.kifaa.finance.domain.FinancialRuleVersion.BusinessTransferMode;
import com.kifaa.finance.domain.FinancialRuleVersion.Status;
import com.kifaa.finance.repository.FinancialRuleVersionRepository;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Validation et approbation des règles financières. Aucune règle ne devient active automatiquement :
 * DRAFT → PENDING_APPROVAL → APPROVED → ACTIVE (l'ancienne version ACTIVE passe SUPERSEDED), ou REJECTED.
 * Toutes les actions sont réservées au Super Admin (contrôle au contrôleur) et tracées dans financial_rule_events
 * (append-only) et le journal d'audit.
 */
@Service
public class FinancialRuleService {

    public record Parameters(BigDecimal transferRateClient, BigDecimal transferRateSupplier, String businessTransferMode,
                             BigDecimal transferRateBusiness, boolean transferConditionConfirmed, String roundingMode,
                             String notes) {
    }

    public record Event(Long id, Long versionId, String action, Long actorUserId, String fromStatus, String toStatus,
                        String details, Instant createdAt) {
    }

    private final FinancialRuleVersionRepository versions;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final Clock clock;

    public FinancialRuleService(FinancialRuleVersionRepository versions, JdbcTemplate jdbc, AuditService audit, Clock clock) {
        this.versions = versions;
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ lecture

    /** Version ACTIVE : la seule référence des opérations. Refus explicite s'il n'y en a aucune. */
    @Transactional(readOnly = true)
    public FinancialRuleVersion requireActive() {
        return versions.findFirstByStatus(Status.ACTIVE.name())
                .orElseThrow(() -> BusinessException.unprocessable("FINANCIAL_RULES_NOT_ACTIVE",
                        "No financial rule version has been approved and activated by the Super Admin"));
    }

    @Transactional(readOnly = true)
    public List<FinancialRuleVersion> all() {
        return versions.findAllByOrderByVersionDesc();
    }

    @Transactional(readOnly = true)
    public List<Event> history() {
        return jdbc.query("SELECT * FROM financial_rule_events ORDER BY created_at DESC, id DESC LIMIT 500",
                (rs, i) -> new Event(rs.getLong("id"), rs.getLong("version_id"), rs.getString("action"),
                        (Long) rs.getObject("actor_user_id", Long.class), rs.getString("from_status"), rs.getString("to_status"),
                        rs.getString("details"), rs.getObject("created_at", java.time.LocalDateTime.class).toInstant(java.time.ZoneOffset.UTC)));
    }

    /** Taux p applicable à l'expéditeur selon son type, d'après la version active. */
    public static BigDecimal transferRate(FinancialRuleVersion v, User sender) {
        if (sender.getAccountType() == User.AccountType.BUSINESS) {
            BusinessTransferMode m = BusinessTransferMode.valueOf(v.getBusinessTransferMode());
            if (m != BusinessTransferMode.RATE) {
                throw BusinessException.unprocessable("TRANSFER_BUSINESS_DISABLED",
                        "Transfers by businesses are not enabled by the active financial rules");
            }
            return v.getTransferRateBusiness();
        }
        return sender.getActiveMode() == User.Mode.SUPPLIER ? v.getTransferRateSupplier() : v.getTransferRateClient();
    }

    /** Type d'utilisateur retenu pour le taux (affichage et journal). */
    public static String senderType(User sender) {
        if (sender.getAccountType() == User.AccountType.BUSINESS) {
            return "BUSINESS";
        }
        return sender.getActiveMode() == User.Mode.SUPPLIER ? "SUPPLIER" : "CLIENT";
    }

    // ------------------------------------------------------------------ écriture (Super Admin)

    @Transactional
    public FinancialRuleVersion createDraft(Long actorId) {
        boolean open = versions.findAll().stream().anyMatch(v -> v.editable() || v.statusEnum() == Status.APPROVED);
        if (open) {
            throw BusinessException.conflict("FINANCIAL_RULE_OPEN_VERSION",
                    "A version is already being prepared or awaiting activation: approve, activate or reject it first");
        }
        FinancialRuleVersion base = versions.findFirstByStatus(Status.ACTIVE.name()).orElse(null);
        Instant now = Instant.now(clock);
        FinancialRuleVersion v = versions.save(FinancialRuleVersion.draftFrom(versions.maxVersion() + 1, base, actorId, now));
        event(v, "CREATED", actorId, null, Status.DRAFT.name(), base == null ? "Nouvelle version" : "Copie de la version " + base.getVersion());
        audit.log(actorId, "FINANCIAL_RULES_DRAFTED", "FinancialRuleVersion", v.getId(), "v" + v.getVersion());
        return v;
    }

    @Transactional
    public FinancialRuleVersion update(Long actorId, Long id, Parameters p) {
        FinancialRuleVersion v = get(id);
        if (!v.editable()) {
            throw BusinessException.conflict("FINANCIAL_RULE_NOT_EDITABLE", "Only a draft or pending version can be modified");
        }
        validate(p);
        List<String> changes = new ArrayList<>();
        diff(changes, "p client", v.getTransferRateClient(), p.transferRateClient());
        diff(changes, "p fournisseur", v.getTransferRateSupplier(), p.transferRateSupplier());
        diff(changes, "entreprise", v.getBusinessTransferMode(), p.businessTransferMode());
        diff(changes, "p entreprise", v.getTransferRateBusiness(),
                BusinessTransferMode.RATE.name().equals(p.businessTransferMode()) ? p.transferRateBusiness() : null);
        diff(changes, "condition de transfert confirmée", v.isTransferConditionConfirmed(), p.transferConditionConfirmed());
        diff(changes, "arrondi", v.getRoundingMode(), p.roundingMode());
        diff(changes, "notes", v.getNotes(), blankToNull(p.notes()));
        if (changes.isEmpty()) {
            return v;
        }
        v.setParameters(p.transferRateClient(), p.transferRateSupplier(), p.businessTransferMode(), p.transferRateBusiness(),
                p.transferConditionConfirmed(), p.roundingMode(), blankToNull(p.notes()), Instant.now(clock));
        String details = String.join(" ; ", changes);
        event(v, "PARAMETERS_CHANGED", actorId, v.getStatus(), v.getStatus(), details);
        audit.log(actorId, "FINANCIAL_RULES_CHANGED", "FinancialRuleVersion", v.getId(), trim(details, 900));
        return v;
    }

    @Transactional
    public FinancialRuleVersion submit(Long actorId, Long id) {
        FinancialRuleVersion v = get(id);
        requireStatus(v, Status.DRAFT);
        v.submit(Instant.now(clock));
        event(v, "SUBMITTED", actorId, Status.DRAFT.name(), v.getStatus(), null);
        return v;
    }

    @Transactional
    public FinancialRuleVersion approve(Long actorId, Long id) {
        FinancialRuleVersion v = get(id);
        requireStatus(v, Status.PENDING_APPROVAL);
        requireComplete(v);
        v.approve(actorId, Instant.now(clock));
        event(v, "APPROVED", actorId, Status.PENDING_APPROVAL.name(), v.getStatus(), summary(v));
        audit.log(actorId, "FINANCIAL_RULES_APPROVED", "FinancialRuleVersion", v.getId(), "v" + v.getVersion());
        return v;
    }

    @Transactional
    public FinancialRuleVersion reject(Long actorId, Long id, String reason) {
        FinancialRuleVersion v = get(id);
        Status from = v.statusEnum();
        if (from != Status.DRAFT && from != Status.PENDING_APPROVAL && from != Status.APPROVED) {
            throw BusinessException.conflict("FINANCIAL_RULE_BAD_STATUS", "This version can no longer be rejected");
        }
        if (reason == null || reason.isBlank()) {
            throw BusinessException.badRequest("REASON_REQUIRED", "A reason is required");
        }
        v.reject(actorId, trim(reason.trim(), 500), Instant.now(clock));
        event(v, "REJECTED", actorId, from.name(), v.getStatus(), trim(reason.trim(), 500));
        audit.log(actorId, "FINANCIAL_RULES_REJECTED", "FinancialRuleVersion", v.getId(), "v" + v.getVersion());
        return v;
    }

    /** Active une version approuvée et complète ; l'ancienne version active est remplacée (SUPERSEDED). */
    @Transactional
    public FinancialRuleVersion activate(Long actorId, Long id) {
        FinancialRuleVersion v = get(id);
        requireStatus(v, Status.APPROVED);
        requireComplete(v);
        Instant now = Instant.now(clock);
        versions.findFirstByStatus(Status.ACTIVE.name()).ifPresent(old -> {
            old.supersede(now);
            versions.saveAndFlush(old);
            event(old, "SUPERSEDED", actorId, Status.ACTIVE.name(), Status.SUPERSEDED.name(), "Remplacée par la version " + v.getVersion());
        });
        v.activate(actorId, now);
        event(v, "ACTIVATED", actorId, Status.APPROVED.name(), v.getStatus(), summary(v));
        audit.log(actorId, "FINANCIAL_RULES_ACTIVATED", "FinancialRuleVersion", v.getId(), "v" + v.getVersion());
        return v;
    }

    // ------------------------------------------------------------------ outils

    private FinancialRuleVersion get(Long id) {
        return versions.findById(id).orElseThrow(() -> BusinessException.notFound("FINANCIAL_RULE_NOT_FOUND", "Not found"));
    }

    private static void requireStatus(FinancialRuleVersion v, Status expected) {
        if (v.statusEnum() != expected) {
            throw BusinessException.conflict("FINANCIAL_RULE_BAD_STATUS", "Expected status " + expected + " but was " + v.getStatus());
        }
    }

    private static void requireComplete(FinancialRuleVersion v) {
        List<String> missing = v.missingRequirements();
        if (!missing.isEmpty()) {
            throw BusinessException.unprocessable("FINANCIAL_RULE_INCOMPLETE", "Missing: " + String.join(", ", missing))
                    .withDetail("missing", String.join(",", missing));
        }
    }

    private static void validate(Parameters p) {
        for (BigDecimal r : new BigDecimal[]{p.transferRateClient(), p.transferRateSupplier()}) {
            if (r != null && !FinancialFormulas.isAllowedTransferRate(r)) {
                throw BusinessException.badRequest("TRANSFER_RATE_NOT_ALLOWED", "p must be 5, 4 or 3.5 %");
            }
        }
        BusinessTransferMode mode;
        try {
            mode = BusinessTransferMode.valueOf(p.businessTransferMode());
        } catch (RuntimeException e) {
            throw BusinessException.badRequest("INVALID_BUSINESS_MODE", "Unknown business transfer mode");
        }
        if (mode == BusinessTransferMode.RATE && p.transferRateBusiness() != null
                && !FinancialFormulas.isAllowedTransferRate(p.transferRateBusiness())) {
            throw BusinessException.badRequest("TRANSFER_RATE_NOT_ALLOWED", "p must be 5, 4 or 3.5 %");
        }
        if (p.roundingMode() != null && !FinancialRuleVersion.ROUNDING_MODES.contains(p.roundingMode())) {
            throw BusinessException.badRequest("INVALID_ROUNDING_MODE", "Unknown rounding mode");
        }
        if (p.notes() != null && p.notes().length() > 2000) {
            throw BusinessException.badRequest("NOTES_TOO_LONG", "Notes are limited to 2000 characters");
        }
    }

    private static void diff(List<String> out, String label, Object before, Object after) {
        boolean same = before instanceof BigDecimal a && after instanceof BigDecimal b ? a.compareTo(b) == 0 : Objects.equals(before, after);
        if (!same) {
            out.add(label + " : " + display(before) + " → " + display(after));
        }
    }

    private static String display(Object o) {
        return o == null ? "—" : o instanceof BigDecimal b ? b.stripTrailingZeros().toPlainString() : String.valueOf(o);
    }

    private static String summary(FinancialRuleVersion v) {
        return "p client=" + display(v.getTransferRateClient()) + "% ; p fournisseur=" + display(v.getTransferRateSupplier())
                + "% ; entreprise=" + v.getBusinessTransferMode()
                + (v.getTransferRateBusiness() != null ? " " + display(v.getTransferRateBusiness()) + "%" : "")
                + " ; CP dépôt=0 ; retrait 1/100×SD ; CP transfert=1,5% ; arrondi=" + v.getRoundingMode();
    }

    private void event(FinancialRuleVersion v, String action, Long actorId, String from, String to, String details) {
        jdbc.update("INSERT INTO financial_rule_events (version_id, action, actor_user_id, from_status, to_status, details, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))", v.getId(), action, actorId, from, to, trim(details, 4000));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    private static String trim(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
