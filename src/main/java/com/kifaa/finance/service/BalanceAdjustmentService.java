package com.kifaa.finance.service;

import com.kifaa.finance.service.FinancialEngine.Adjustment;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.AppEnvironment;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Crédit / débit manuel du solde d'un client, réservé au Super Admin (contrôle d'accès dans le contrôleur).
 * Passe par le moteur financier et le grand livre (contrepartie PLATFORM_ADJUSTMENTS) : jamais de modification directe
 * de solde. Motif obligatoire, opération journalisée (audit + journal financier) et idempotente par clé.
 */
@Service
public class BalanceAdjustmentService {

    /** Garde-fou contre une faute de frappe (un zéro de trop) : 10 000 000 FCFA par opération. */
    public static final long MAX_AMOUNT = 10_000_000L;

    private final FinancialEngine engine;
    private final UserRepository users;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final AppEnvironment env;

    public BalanceAdjustmentService(FinancialEngine engine, UserRepository users, AuditService audit, JdbcTemplate jdbc,
                                    AppEnvironment env) {
        this.engine = engine;
        this.users = users;
        this.audit = audit;
        this.jdbc = jdbc;
        this.env = env;
    }

    @Transactional
    public Adjustment adjust(Long actorId, Long userId, String direction, long amount, String reason, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 100) {
            throw BusinessException.badRequest("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key header required");
        }
        String dir = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        if (!dir.equals("CREDIT") && !dir.equals("DEBIT")) {
            throw BusinessException.badRequest("ADJUST_BAD_DIRECTION", "direction must be CREDIT or DEBIT");
        }
        if (amount <= 0 || amount > MAX_AMOUNT) {
            throw BusinessException.unprocessable("ADJUST_BAD_AMOUNT", "Amount out of range");
        }
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw BusinessException.badRequest("REASON_REQUIRED", "A reason is required");
        }
        if (why.length() > 400) {
            why = why.substring(0, 400);
        }
        User u = users.findById(userId).orElseThrow(() -> BusinessException.notFound("USER_NOT_FOUND", "User not found"));
        if (u.getAccountType() == User.AccountType.STAFF) {
            throw BusinessException.unprocessable("ADJUST_STAFF_ACCOUNT", "Staff accounts have no wallet");
        }
        String reference = "ADJ-" + Hashing.sha256Hex(actorId + ":" + userId + ":" + idempotencyKey)
                .substring(0, 20).toUpperCase(Locale.ROOT);
        Adjustment a = engine.adminAdjust(userId, reference, dir.equals("CREDIT"), amount, why, actorId);
        if (!a.alreadyDone()) {
            audit.log(actorId, "BALANCE_ADMIN_" + dir, "User", userId,
                    reference + " amount=" + amount + " sd " + a.sdBefore() + "->" + a.sdAfter() + " reason=" + why);
        }
        return a;
    }

    /** Derniers ajustements manuels (tous comptes, ou un seul), avec le motif. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> recent(Long userId, int limit) {
        String sql = "SELECT fo.reference, fo.operation_type AS type, fo.user_id AS userId, u.user_code AS userCode, "
                + "fo.initial_amount AS amount, fo.sd_before AS sdBefore, fo.sd_after AS sdAfter, fo.created_at AS createdAt, "
                + "lj.description, lj.created_by_user_id AS actorId "
                + "FROM financial_operations fo JOIN users u ON u.id = fo.user_id "
                + "LEFT JOIN ledger_journals lj ON lj.idempotency_key = CONCAT('admin-adjust:', fo.reference) "
                + "WHERE fo.operation_type IN ('ADMIN_CREDIT', 'ADMIN_DEBIT') AND fo.environment = ?"
                + (userId == null ? "" : " AND fo.user_id = ?")
                + " ORDER BY fo.id DESC LIMIT " + Math.max(1, Math.min(limit, 200));
        List<Map<String, Object>> rows = userId == null ? jdbc.queryForList(sql, env.financial())
                : jdbc.queryForList(sql, env.financial(), userId);
        rows.forEach(m -> {
            m.computeIfPresent("createdAt", (k, v) -> v instanceof LocalDateTime l ? l.toInstant(ZoneOffset.UTC) : v);
            m.computeIfPresent("description", (k, v) -> {
                String d = v.toString();
                int i = d.indexOf(" : ");
                return i >= 0 ? d.substring(i + 3) : d;
            });
        });
        return rows;
    }
}
