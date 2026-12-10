package com.kifaa.identityaccess.web;

import io.swagger.v3.oas.annotations.tags.Tag;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Clients, fournisseurs et entreprises actifs (en ligne, aujourd'hui, 7 jours) — permission USER_ACTIVITY_READ. */
@RestController
@RequestMapping("/api/v1/admin/activity")
@Tag(name = "Admin - activité")
public class AdminActivityController {

    /** En ligne : activité dans les 3 dernières minutes. */
    static final int ONLINE_MINUTES = 3;

    public record ActiveUser(Long id, String userCode, String name, String email, String phone, String accountType,
                             String activeMode, String kind, Instant lastSeenAt, boolean online) {
    }

    private final JdbcTemplate jdbc;

    public AdminActivityController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('USER_ACTIVITY_READ')")
    public Map<String, Object> active(@RequestParam(defaultValue = "today") String window,
                                      @RequestParam(defaultValue = "ALL") String kind,
                                      @RequestParam(required = false) String q) {
        String since = switch (window) {
            case "online" -> "UTC_TIMESTAMP(6) - INTERVAL " + ONLINE_MINUTES + " MINUTE";
            case "week" -> "UTC_TIMESTAMP(6) - INTERVAL 7 DAY";
            case "month" -> "UTC_TIMESTAMP(6) - INTERVAL 30 DAY";
            default -> "UTC_TIMESTAMP(6) - INTERVAL 24 HOUR";
        };
        String kindSql = switch (kind) {
            case "CLIENT" -> " AND u.account_type = 'INDIVIDUAL' AND (u.active_mode IS NULL OR u.active_mode = 'CLIENT')";
            case "SUPPLIER" -> " AND u.account_type = 'INDIVIDUAL' AND u.active_mode = 'SUPPLIER'";
            case "BUSINESS" -> " AND u.account_type = 'BUSINESS'";
            default -> "";
        };
        List<Object> args = new ArrayList<>();
        String search = "";
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase().replace("%", "") + "%";
            search = " AND (LOWER(u.user_code) LIKE ? OR LOWER(u.email) LIKE ? OR u.phone LIKE ? OR LOWER(CONCAT(p.first_name, ' ', p.last_name)) LIKE ?"
                    + " OR LOWER(b.company_name) LIKE ?)";
            for (int i = 0; i < 5; i++) {
                args.add(like);
            }
        }
        String base = " FROM users u LEFT JOIN user_profiles p ON p.user_id = u.id LEFT JOIN business_profiles b ON b.user_id = u.id"
                + " WHERE u.account_type <> 'STAFF' AND u.status = 'ACTIVE' AND u.last_seen_at >= " + since;
        List<ActiveUser> users = jdbc.query("SELECT u.id, u.user_code, u.email, u.phone, u.account_type, u.active_mode, u.last_seen_at,"
                + " p.first_name, p.last_name, b.company_name, (u.last_seen_at >= UTC_TIMESTAMP(6) - INTERVAL " + ONLINE_MINUTES
                + " MINUTE) AS online" + base + kindSql + search + " ORDER BY u.last_seen_at DESC LIMIT 300",
                AdminActivityController::row, args.toArray());

        Map<String, Object> counts = new LinkedHashMap<>();
        for (String w : List.of("online", "today", "week")) {
            String s = switch (w) {
                case "online" -> "UTC_TIMESTAMP(6) - INTERVAL " + ONLINE_MINUTES + " MINUTE";
                case "week" -> "UTC_TIMESTAMP(6) - INTERVAL 7 DAY";
                default -> "UTC_TIMESTAMP(6) - INTERVAL 24 HOUR";
            };
            Map<String, Object> c = jdbc.queryForMap("SELECT COUNT(*) AS total,"
                    + " SUM(account_type = 'INDIVIDUAL' AND (active_mode IS NULL OR active_mode = 'CLIENT')) AS clients,"
                    + " SUM(account_type = 'INDIVIDUAL' AND active_mode = 'SUPPLIER') AS suppliers,"
                    + " SUM(account_type = 'BUSINESS') AS businesses FROM users"
                    + " WHERE account_type <> 'STAFF' AND status = 'ACTIVE' AND last_seen_at >= " + s);
            Map<String, Long> m = new LinkedHashMap<>();
            c.forEach((k, v) -> m.put(k, v == null ? 0L : ((Number) v).longValue()));
            counts.put(w, m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("counts", counts);
        out.put("users", users);
        out.put("onlineMinutes", ONLINE_MINUTES);
        return out;
    }

    private static ActiveUser row(ResultSet rs, int i) throws SQLException {
        String type = rs.getString("account_type");
        String mode = rs.getString("active_mode");
        String company = rs.getString("company_name");
        String first = rs.getString("first_name");
        String last = rs.getString("last_name");
        String name = "BUSINESS".equals(type) && company != null ? company : ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
        String kind = "BUSINESS".equals(type) ? "BUSINESS" : "SUPPLIER".equals(mode) ? "SUPPLIER" : "CLIENT";
        Object seen = rs.getObject("last_seen_at");
        Instant lastSeen = seen instanceof LocalDateTime l ? l.toInstant(ZoneOffset.UTC)
                : seen instanceof java.sql.Timestamp t ? t.toLocalDateTime().toInstant(ZoneOffset.UTC) : null;
        return new ActiveUser(rs.getLong("id"), rs.getString("user_code"), name, rs.getString("email"), rs.getString("phone"), type, mode,
                kind, lastSeen, rs.getBoolean("online"));
    }
}
