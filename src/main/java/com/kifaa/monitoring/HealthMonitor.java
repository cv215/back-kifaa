package com.kifaa.monitoring;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.notification.NotificationSender;
import com.kifaa.notification.push.WebPushService;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Contrôle constant de la santé de KIFAA (chaque minute) : base de données, erreurs serveur, e-mails, paiements,
 * retraits, mémoire, processeur et disque. Chaque relevé est conservé 30 jours pour l'analyse.
 * <p>
 * Un composant en anomalie sur deux contrôles de suite (la base de données : dès le premier) ouvre un incident et
 * prévient le super administrateur et les administrateurs par e-mail et notification push ; ils sont prévenus
 * aussi quand l'incident s'aggrave et quand il est résolu. Base de données indisponible : l'incident est gardé en
 * mémoire et enregistré dès son retour ; l'alerte part par e-mail aux adresses connues au dernier contrôle réussi.
 * Arrêt complet du serveur : rien ne peut partir pendant l'arrêt ; au redémarrage, l'interruption est enregistrée
 * et signalée.
 */
@Service
public class HealthMonitor {

    private static final Logger log = LoggerFactory.getLogger(HealthMonitor.class);
    public static final String UP = "UP";
    public static final String DEGRADED = "DEGRADED";
    public static final String DOWN = "DOWN";
    public static final String DISABLED = "DISABLED";
    static final String WARNING = "WARNING";
    static final String CRITICAL = "CRITICAL";
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("dd/MM HH:mm", Locale.FRENCH);

    /** Un composant contrôlé. value : mesure courte affichée (ex. « 12 ms ») ; detail : le problème constaté. */
    public record Check(String code, String status, String value, String detail) {
    }

    public record Snapshot(Instant checkedAt, String overall, List<Check> checks, Integer dbMs, int errors, Integer heapPct,
                           Integer cpuPct) {
    }

    /** Incident en cours, tenu en mémoire et recopié en base. */
    static final class Live {
        Long id;
        final String component;
        String severity;
        String title;
        String detail;
        final Instant startedAt;
        Instant lastSeenAt;
        int checks;
        boolean dirty = true;

        Live(String component, String severity, String title, String detail, Instant at) {
            this.component = component;
            this.severity = severity;
            this.title = title;
            this.detail = detail;
            this.startedAt = at;
            this.lastSeenAt = at;
            this.checks = 1;
        }
    }

    record Recipient(Long id, String email) {
    }

    private final JdbcTemplate jdbc;
    private final HealthSignals signals;
    private final NotificationSender sender;
    private final WebPushService push;
    private final ObjectMapper json;
    private final Clock clock;
    private final boolean enabled;
    private final boolean mailEnabled;
    private final long gapNotifyMinutes;
    private final ZoneId zone;

    private final Map<String, Integer> failing = new ConcurrentHashMap<>();
    private final Map<String, Live> open = new ConcurrentHashMap<>();
    private final Deque<Live> pendingResolutions = new ArrayDeque<>();
    private final Deque<Snapshot> unsaved = new ArrayDeque<>();
    volatile List<Recipient> recipients = List.of();
    private volatile Snapshot last;
    private volatile boolean started;
    private Instant lastErrorsMark;
    private Instant lastPurge = Instant.EPOCH;

    public HealthMonitor(JdbcTemplate jdbc, HealthSignals signals, NotificationSender sender, WebPushService push,
                         ObjectMapper json, Clock clock,
                         @Value("${kifaa.health.enabled:true}") boolean enabled,
                         @Value("${kifaa.mail.enabled:false}") boolean mailEnabled,
                         @Value("${kifaa.health.gap-notify-minutes:10}") long gapNotifyMinutes,
                         @Value("${kifaa.health.zone:Africa/Douala}") String zone) {
        this.jdbc = jdbc;
        this.signals = signals;
        this.sender = sender;
        this.push = push;
        this.json = json;
        this.clock = clock;
        this.enabled = enabled;
        this.mailEnabled = mailEnabled;
        this.gapNotifyMinutes = gapNotifyMinutes;
        this.zone = ZoneId.of(zone);
    }

    public Snapshot last() {
        return last;
    }

    /** Incidents en cours (mémoire) : disponibles même quand la base ne répond plus. */
    public List<Live> openIncidents() {
        return open.values().stream().sorted((a, b) -> a.startedAt.compareTo(b.startedAt)).toList();
    }

    @Scheduled(fixedDelayString = "${kifaa.health.interval-ms:60000}", initialDelayString = "${kifaa.health.initial-delay-ms:20000}")
    public void scheduled() {
        if (enabled) {
            run();
        }
    }

    /** Un contrôle complet ; appelé chaque minute, ou à la demande depuis l'écran des administrateurs. */
    public synchronized Snapshot run() {
        Instant now = Instant.now(clock);
        try {
            if (!started) {
                startup(now);
            }
            Snapshot s = measure(now);
            last = s;
            boolean dbUp = !DOWN.equals(status(s, "DATABASE"));
            if (dbUp) {
                refreshRecipients();
            }
            track(s, now);
            if (dbUp) {
                flush();
                purge(now);
            } else {
                unsaved.addLast(s);
                while (unsaved.size() > 1440) {
                    unsaved.removeFirst();
                }
            }
            return s;
        } catch (RuntimeException e) {
            log.warn("Contrôle de santé interrompu : {}", e.toString());
            return last;
        }
    }

    // ---------- Mesures ----------

    Snapshot measure(Instant now) {
        List<Check> checks = new ArrayList<>();
        Integer dbMs = null;
        long t0 = System.nanoTime();
        boolean dbUp;
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            dbMs = (int) Duration.ofNanos(System.nanoTime() - t0).toMillis();
            dbUp = true;
            checks.add(new Check("DATABASE", dbMs > 1500 ? DEGRADED : UP, dbMs + " ms",
                    dbMs > 1500 ? "La base de données répond lentement (" + dbMs + " ms)." : null));
        } catch (RuntimeException e) {
            dbUp = false;
            checks.add(new Check("DATABASE", DOWN, "—", "La base de données ne répond pas : " + reason(e)));
        }

        Instant since = lastErrorsMark == null ? now.minus(Duration.ofMinutes(1)) : lastErrorsMark;
        lastErrorsMark = now;
        int newErrors = signals.errorsSince(since);
        int errors15 = signals.errorsSince(now.minus(Duration.ofMinutes(15)));
        String errStatus = errors15 >= 25 ? DOWN : errors15 >= 5 ? DEGRADED : UP;
        String errDetail = null;
        if (!UP.equals(errStatus)) {
            var e = signals.recentErrors(1).stream().findFirst().orElse(null);
            errDetail = errors15 + " erreurs serveur en 15 min" + (e == null ? "." : " ; dernière : " + e.type()
                    + " sur " + e.method() + " " + e.path() + (e.message().isBlank() ? "" : " — " + e.message()));
        }
        checks.add(new Check("API_ERRORS", errStatus, errors15 + " / 15 min", errDetail));

        checks.add(mailCheck());

        if (dbUp) {
            checks.add(guard("PAYMENTS", this::paymentsCheck));
            checks.add(guard("PAYOUTS", this::payoutsCheck));
        } else {
            checks.add(new Check("PAYMENTS", "UNKNOWN", "—", "Non mesurable sans base de données."));
            checks.add(new Check("PAYOUTS", "UNKNOWN", "—", "Non mesurable sans base de données."));
        }

        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        int heapPct = (int) Math.round(100.0 * used / rt.maxMemory());
        checks.add(new Check("MEMORY", heapPct >= 97 ? DOWN : heapPct >= 90 ? DEGRADED : UP,
                heapPct + " % (" + (used >> 20) + " / " + (rt.maxMemory() >> 20) + " Mo)",
                heapPct >= 90 ? "Mémoire presque pleine : " + heapPct + " % utilisés." : null));

        Integer cpuPct = null;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            double load = os.getCpuLoad();
            if (load >= 0) {
                cpuPct = (int) Math.round(load * 100);
            }
        }
        checks.add(cpuPct == null ? new Check("CPU", "UNKNOWN", "—", null)
                : new Check("CPU", cpuPct >= 95 ? DEGRADED : UP, cpuPct + " %",
                cpuPct >= 95 ? "Processeur saturé : " + cpuPct + " %." : null));

        File disk = new File(System.getProperty("java.io.tmpdir"));
        long total = disk.getTotalSpace();
        if (total > 0) {
            int freePct = (int) Math.round(100.0 * disk.getUsableSpace() / total);
            checks.add(new Check("DISK", freePct < 3 ? DOWN : freePct < 10 ? DEGRADED : UP, freePct + " % libres",
                    freePct < 10 ? "Espace disque faible : " + freePct + " % libres." : null));
        }

        String overall = UP;
        for (Check c : checks) {
            overall = worst(overall, c.status());
        }
        return new Snapshot(now, overall, checks, dbMs, newErrors, heapPct, cpuPct);
    }

    private Check mailCheck() {
        if (!mailEnabled) {
            return new Check("MAIL", DISABLED, "désactivé", "Envoi d'e-mails désactivé (MAIL_ENABLED=false).");
        }
        List<HealthSignals.MailOutcome> mails = signals.recentMails();
        if (mails.isEmpty()) {
            return new Check("MAIL", UP, "aucun envoi récent", null);
        }
        long failures = mails.stream().limit(3).filter(m -> !m.ok()).count();
        HealthSignals.MailOutcome lastFail = mails.stream().filter(m -> !m.ok()).findFirst().orElse(null);
        if (mails.size() >= 2 && failures >= Math.min(3, mails.size())) {
            return new Check("MAIL", DOWN, "échecs", "Les derniers e-mails ne partent plus : " + lastFail.reason());
        }
        if (!mails.get(0).ok()) {
            return new Check("MAIL", DEGRADED, "échec récent", "Dernier e-mail non envoyé : " + mails.get(0).reason());
        }
        return new Check("MAIL", UP, "envoi OK", null);
    }

    private Check paymentsCheck() {
        Instant now = Instant.now(clock);
        Integer unknown = jdbc.queryForObject("SELECT COUNT(*) FROM payments WHERE status = 'UNKNOWN' AND created_at < ? AND created_at > ?",
                Integer.class, ts(now.minus(Duration.ofMinutes(30))), ts(now.minus(Duration.ofDays(2))));
        Map<String, Object> h = jdbc.queryForMap("SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END), 0) AS failed "
                + "FROM payments WHERE created_at > ?", ts(now.minus(Duration.ofHours(1))));
        int total = ((Number) h.get("total")).intValue();
        int failed = ((Number) h.get("failed")).intValue();
        boolean failingRate = total >= 5 && failed * 2 >= total;
        String status = (unknown != null && unknown >= 3) || failingRate ? DEGRADED : UP;
        String detail = null;
        if (DEGRADED.equals(status)) {
            List<String> parts = new ArrayList<>();
            if (unknown != null && unknown >= 3) {
                parts.add(unknown + " paiements sans réponse du prestataire depuis plus de 30 min");
            }
            if (failingRate) {
                parts.add(failed + " paiements échoués sur " + total + " dans l'heure");
            }
            detail = String.join(" ; ", parts) + ".";
        }
        return new Check("PAYMENTS", status, total + " / h · " + failed + " échec(s)", detail);
    }

    private Check payoutsCheck() {
        Instant now = Instant.now(clock);
        Integer stuck = jdbc.queryForObject("SELECT COUNT(*) FROM payouts WHERE status = 'SENT' AND created_at < ? AND created_at > ?",
                Integer.class, ts(now.minus(Duration.ofHours(2))), ts(now.minus(Duration.ofDays(7))));
        Integer failed = jdbc.queryForObject("SELECT COUNT(*) FROM payouts WHERE status = 'FAILED' AND created_at > ?",
                Integer.class, ts(now.minus(Duration.ofHours(24))));
        int s = stuck == null ? 0 : stuck;
        int f = failed == null ? 0 : failed;
        String status = s >= 1 || f >= 5 ? DEGRADED : UP;
        String detail = null;
        if (DEGRADED.equals(status)) {
            detail = (s >= 1 ? s + " retrait(s) envoyé(s) sans confirmation depuis plus de 2 h" : "")
                    + (s >= 1 && f >= 5 ? " ; " : "") + (f >= 5 ? f + " retraits échoués en 24 h" : "") + ".";
        }
        return new Check("PAYOUTS", status, s + " en attente · " + f + " échec(s) / 24 h", detail);
    }

    private Check guard(String code, java.util.function.Supplier<Check> c) {
        try {
            return c.get();
        } catch (RuntimeException e) {
            return new Check(code, "UNKNOWN", "—", "Mesure impossible : " + reason(e));
        }
    }

    // ---------- Incidents ----------

    void track(Snapshot s, Instant now) {
        for (Check c : s.checks()) {
            boolean bad = DEGRADED.equals(c.status()) || DOWN.equals(c.status());
            Live live = open.get(c.code());
            if (bad) {
                int n = failing.merge(c.code(), 1, Integer::sum);
                String severity = DOWN.equals(c.status()) ? CRITICAL : WARNING;
                if (live == null) {
                    if (n >= 2 || "DATABASE".equals(c.code()) && DOWN.equals(c.status())) {
                        live = new Live(c.code(), severity, title(c), c.detail(), now);
                        open.put(c.code(), live);
                        alert(live, false);
                    }
                } else {
                    boolean worse = CRITICAL.equals(severity) && WARNING.equals(live.severity);
                    live.severity = worse ? CRITICAL : live.severity;
                    live.title = worse ? title(c) : live.title;
                    live.detail = c.detail() == null ? live.detail : c.detail();
                    live.lastSeenAt = now;
                    live.checks++;
                    live.dirty = true;
                    if (worse) {
                        alert(live, true);
                    }
                }
            } else {
                failing.remove(c.code());
                if (live != null && (UP.equals(c.status()) || DISABLED.equals(c.status()))) {
                    open.remove(c.code());
                    live.lastSeenAt = now;
                    pendingResolutions.addLast(live);
                    resolved(live, now);
                }
            }
        }
    }

    private void startup(Instant now) {
        started = true;
        try {
            jdbc.query("SELECT id, component, severity, title, detail, started_at, last_seen_at, checks FROM system_incidents "
                    + "WHERE resolved_at IS NULL", rs -> {
                Live l = new Live(rs.getString("component"), rs.getString("severity"), rs.getString("title"),
                        rs.getString("detail"), rs.getTimestamp("started_at").toInstant());
                l.id = rs.getLong("id");
                l.lastSeenAt = rs.getTimestamp("last_seen_at").toInstant();
                l.checks = rs.getInt("checks");
                l.dirty = false;
                open.put(l.component, l);
            });
            Timestamp lastAt = jdbc.queryForObject("SELECT MAX(checked_at) FROM health_samples", Timestamp.class);
            if (lastAt != null) {
                Duration gap = Duration.between(lastAt.toInstant(), now);
                if (gap.toMinutes() >= Math.max(3, gapNotifyMinutes)) {
                    String detail = "Aucun contrôle entre " + HM.format(lastAt.toInstant().atZone(zone)) + " et "
                            + HM.format(now.atZone(zone)) + " (" + human(gap) + ") : serveur arrêté, redémarré ou mis en veille.";
                    jdbc.update("INSERT INTO system_incidents (component, severity, title, detail, started_at, last_seen_at, resolved_at, checks) "
                            + "VALUES ('SERVER', 'CRITICAL', ?, ?, ?, ?, ?, 0)", "Interruption du service", detail,
                            ts(lastAt.toInstant()), ts(now), ts(now));
                    refreshRecipients();
                    send("KIFAA est de nouveau disponible / KIFAA is back online",
                            "Le serveur KIFAA vient de redémarrer après une interruption de " + human(gap) + ".\n" + detail
                                    + "\n\nDétails : Administration > Santé de l'application.");
                }
            }
        } catch (RuntimeException e) {
            log.info("Historique de santé indisponible au démarrage ({}).", e.getClass().getSimpleName());
        }
    }

    private void flush() {
        try {
            while (!unsaved.isEmpty()) {
                save(unsaved.removeFirst());
            }
            save(last);
            for (Live l : open.values()) {
                if (l.id == null) {
                    var kh = new org.springframework.jdbc.support.GeneratedKeyHolder();
                    jdbc.update(con -> {
                        var ps = con.prepareStatement("INSERT INTO system_incidents (component, severity, title, detail, started_at, last_seen_at, checks) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?)", new String[] {"id"});
                        ps.setString(1, l.component);
                        ps.setString(2, l.severity);
                        ps.setString(3, l.title);
                        ps.setString(4, l.detail);
                        ps.setTimestamp(5, ts(l.startedAt));
                        ps.setTimestamp(6, ts(l.lastSeenAt));
                        ps.setInt(7, l.checks);
                        return ps;
                    }, kh);
                    l.id = kh.getKey() == null ? null : kh.getKey().longValue();
                    l.dirty = false;
                } else if (l.dirty) {
                    jdbc.update("UPDATE system_incidents SET severity = ?, title = ?, detail = ?, last_seen_at = ?, checks = ? WHERE id = ?",
                            l.severity, l.title, l.detail, ts(l.lastSeenAt), l.checks, l.id);
                    l.dirty = false;
                }
            }
            while (!pendingResolutions.isEmpty()) {
                Live l = pendingResolutions.peekFirst();
                if (l.id == null) {
                    jdbc.update("INSERT INTO system_incidents (component, severity, title, detail, started_at, last_seen_at, resolved_at, checks) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", l.component, l.severity, l.title, l.detail, ts(l.startedAt),
                            ts(l.lastSeenAt), ts(l.lastSeenAt), l.checks);
                } else {
                    jdbc.update("UPDATE system_incidents SET resolved_at = ?, last_seen_at = ?, checks = ?, detail = ? WHERE id = ?",
                            ts(l.lastSeenAt), ts(l.lastSeenAt), l.checks, l.detail, l.id);
                }
                pendingResolutions.removeFirst();
            }
        } catch (RuntimeException e) {
            log.warn("Enregistrement du contrôle de santé impossible : {}", e.toString());
        }
    }

    private void save(Snapshot s) {
        if (s == null) {
            return;
        }
        Map<String, String> comps = new LinkedHashMap<>();
        s.checks().forEach(c -> comps.put(c.code(), c.status()));
        String compsJson;
        try {
            compsJson = json.writeValueAsString(comps);
        } catch (Exception e) {
            compsJson = "{}";
        }
        jdbc.update("INSERT INTO health_samples (checked_at, overall, components, db_ms, errors, heap_pct, cpu_pct) VALUES (?, ?, ?, ?, ?, ?, ?)",
                ts(s.checkedAt()), s.overall(), compsJson, s.dbMs(), s.errors(), s.heapPct(), s.cpuPct());
    }

    private void purge(Instant now) {
        if (Duration.between(lastPurge, now).toHours() < 6) {
            return;
        }
        lastPurge = now;
        try {
            jdbc.update("DELETE FROM health_samples WHERE checked_at < ?", ts(now.minus(Duration.ofDays(30))));
            jdbc.update("DELETE FROM system_incidents WHERE resolved_at IS NOT NULL AND resolved_at < ?", ts(now.minus(Duration.ofDays(180))));
        } catch (RuntimeException e) {
            log.info("Purge des relevés de santé impossible ({}).", e.getClass().getSimpleName());
        }
    }

    // ---------- Alertes ----------

    private void refreshRecipients() {
        try {
            recipients = jdbc.query("SELECT DISTINCT u.id, u.email FROM users u JOIN user_roles ur ON ur.user_id = u.id "
                    + "JOIN roles r ON r.id = ur.role_id WHERE r.code IN ('SUPER_ADMIN', 'ADMIN') AND u.status = 'ACTIVE'",
                    (rs, i) -> new Recipient(rs.getLong(1), rs.getString(2)));
        } catch (RuntimeException e) {
            log.info("Liste des administrateurs indisponible ({}) : dernière liste connue conservée.", e.getClass().getSimpleName());
        }
    }

    private void alert(Live l, boolean worse) {
        String level = CRITICAL.equals(l.severity) ? "PANNE" : "Alerte";
        String subject = (worse ? "Aggravation — " : "") + level + " : " + l.title + " / " + (CRITICAL.equals(l.severity) ? "Outage" : "Warning")
                + " : " + l.component;
        String body = level + " détectée sur KIFAA à " + HM.format(l.startedAt.atZone(zone)) + ".\n\n"
                + "Composant : " + l.component + "\nProblème : " + (l.detail == null ? l.title : l.detail)
                + "\n\nSuivi en direct : Administration > Santé de l'application.";
        send(subject, body);
    }

    private void resolved(Live l, Instant now) {
        send("Résolu : " + l.title + " / Resolved: " + l.component,
                "Le problème « " + l.title + " » est résolu à " + HM.format(now.atZone(zone)) + " après "
                        + human(Duration.between(l.startedAt, now)) + ".\nDernier problème constaté : "
                        + (l.detail == null ? "—" : l.detail));
    }

    private void send(String subject, String body) {
        List<Recipient> to = recipients;
        if (to.isEmpty()) {
            log.warn("Alerte de santé sans destinataire : {}", subject);
            return;
        }
        String[] parts = subject.split(" / ", 2);
        for (Recipient r : to) {
            try {
                sender.sendEmail(r.email(), "KIFAA - " + subject, body);
            } catch (RuntimeException e) {
                log.warn("Alerte de santé non envoyée par e-mail à l'administrateur {} : {}", r.id(), e.getMessage());
            }
            try {
                push.sendToUser(r.id(), new WebPushService.Message(parts[0], body.length() > 180 ? body.substring(0, 179) + "…" : body,
                        "/admin/health", "kifaa-health"));
            } catch (RuntimeException e) {
                log.debug("Notification push de santé non envoyée : {}", e.getMessage());
            }
        }
        log.info("Alerte de santé envoyée à {} administrateur(s) : {}", to.size(), subject);
    }

    // ---------- Outils ----------

    static String title(Check c) {
        boolean down = DOWN.equals(c.status());
        return switch (c.code()) {
            case "DATABASE" -> down ? "Base de données injoignable" : "Base de données lente";
            case "API_ERRORS" -> down ? "Erreurs serveur en masse" : "Erreurs serveur répétées";
            case "MAIL" -> down ? "Les e-mails ne partent plus" : "Échec d'envoi d'e-mail";
            case "PAYMENTS" -> "Paiements en difficulté";
            case "PAYOUTS" -> "Retraits en attente ou en échec";
            case "MEMORY" -> down ? "Mémoire saturée" : "Mémoire presque pleine";
            case "CPU" -> "Processeur saturé";
            case "DISK" -> down ? "Disque plein" : "Espace disque faible";
            default -> "Anomalie : " + c.code();
        };
    }

    static String worst(String a, String b) {
        return rank(b) > rank(a) ? b : a;
    }

    static int rank(String s) {
        return switch (s) {
            case DOWN -> 2;
            case DEGRADED -> 1;
            default -> 0;
        };
    }

    private static String status(Snapshot s, String code) {
        return s.checks().stream().filter(c -> c.code().equals(code)).map(Check::status).findFirst().orElse(UP);
    }

    static String human(Duration d) {
        long m = Math.max(0, d.toMinutes());
        if (m < 1) {
            return "moins d'une minute";
        }
        if (m < 60) {
            return m + " min";
        }
        long h = m / 60;
        return h < 48 ? h + " h " + (m % 60 == 0 ? "" : (m % 60) + " min") : (h / 24) + " jours";
    }

    private static String reason(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String m = root.getMessage() == null ? "" : root.getMessage();
        m = HealthSignals.sanitize(m);
        return root.getClass().getSimpleName() + (m.isBlank() ? "" : " — " + (m.length() > 240 ? m.substring(0, 239) + "…" : m));
    }

    static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }

    Map<String, String> parse(String components) {
        try {
            return json.readValue(components, new TypeReference<Map<String, String>>() { });
        } catch (Exception e) {
            return Map.of();
        }
    }
}
