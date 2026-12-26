package com.kifaa.monitoring;

import com.kifaa.identityaccess.security.CurrentUser;
import com.kifaa.monitoring.HealthMonitor.Check;
import com.kifaa.monitoring.HealthMonitor.Snapshot;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.lang.management.ManagementFactory;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Santé de l'application, réservée au super administrateur et aux administrateurs. */
@RestController
@RequestMapping("/api/v1/admin/health")
@PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('ADMIN')")
public class HealthController {

    public record IncidentView(Long id, String component, String severity, String title, String detail, Instant startedAt,
                               Instant lastSeenAt, Instant resolvedAt, int checks, boolean acknowledged, long durationMinutes) {
    }

    public record Summary(String overall, Instant checkedAt, List<IncidentView> openIncidents) {
    }

    public record Uptime(double available, double healthy, int samples) {
    }

    public record Bucket(Instant from, String status) {
    }

    public record Hour(Instant hour, Integer dbAvgMs, Integer dbMaxMs, int errors, Integer heapMax, Integer cpuMax, int samples) {
    }

    public record Day(LocalDate day, double available, int downMinutes, int degradedMinutes, int errors, Integer dbAvgMs, int samples) {
    }

    public record Finding(String level, String text) {
    }

    public record Runtime(Instant startedAt, long uptimeMinutes, String java, int processors, long heapMaxMb, long totalErrors) {
    }

    public record Report(Summary summary, List<Check> checks, Uptime uptime24h, Uptime uptime7d, Map<String, Double> componentUptime24h,
                         List<Bucket> timeline, List<Hour> hours, List<Day> days, List<IncidentView> incidents,
                         List<HealthSignals.ServerError> errors, int errors24h, int incidents7d, List<Finding> analysis,
                         Runtime runtime) {
    }

    private final HealthMonitor monitor;
    private final HealthSignals signals;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final Clock clock;
    private final ZoneId zone;

    public HealthController(HealthMonitor monitor, HealthSignals signals, JdbcTemplate jdbc, AuditService audit, Clock clock,
                            @Value("${kifaa.health.zone:Africa/Douala}") String zone) {
        this.monitor = monitor;
        this.signals = signals;
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
        this.zone = ZoneId.of(zone);
    }

    /** Léger : interrogé chaque minute par l'interface pour afficher le bandeau d'alerte. */
    @GetMapping("/summary")
    public ResponseEntity<Summary> summary() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(summary(current()));
    }

    @GetMapping
    public ResponseEntity<Report> report() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(build(current()));
    }

    @PostMapping("/check")
    public Report checkNow() {
        return build(monitor.run());
    }

    @PostMapping("/incidents/{id}/ack")
    public void acknowledge(@PathVariable Long id) {
        Long me = CurrentUser.id();
        int n = jdbc.update("UPDATE system_incidents SET acknowledged_by = ?, acknowledged_at = ? WHERE id = ? AND acknowledged_at IS NULL",
                me, Timestamp.from(Instant.now(clock)), id);
        if (n == 0) {
            throw BusinessException.notFound("INCIDENT_NOT_FOUND", "Incident not found or already acknowledged");
        }
        audit.log(me, "HEALTH_INCIDENT_ACK", "SystemIncident", id, null);
    }

    // ---------- Construction ----------

    private Snapshot current() {
        Snapshot s = monitor.last();
        return s != null ? s : monitor.run();
    }

    private Summary summary(Snapshot s) {
        Instant now = Instant.now(clock);
        List<IncidentView> open = monitor.openIncidents().stream()
                .map(l -> new IncidentView(l.id, l.component, l.severity, l.title, l.detail, l.startedAt, l.lastSeenAt, null,
                        l.checks, false, Duration.between(l.startedAt, now).toMinutes()))
                .toList();
        return new Summary(s == null ? "UNKNOWN" : s.overall(), s == null ? null : s.checkedAt(), open);
    }

    private record Row(Instant at, String overall, String components, Integer dbMs, int errors, Integer heap, Integer cpu) {
    }

    private Report build(Snapshot s) {
        Instant now = Instant.now(clock);
        Summary summary = summary(s);
        List<Row> rows = List.of();
        List<Day> days = new ArrayList<>();
        List<IncidentView> incidents = new ArrayList<>();
        int incidents7d = 0;
        Uptime u7 = new Uptime(0, 0, 0);
        try {
            rows = jdbc.query("SELECT checked_at, overall, components, db_ms, errors, heap_pct, cpu_pct FROM health_samples "
                            + "WHERE checked_at >= ? ORDER BY checked_at",
                    (rs, i) -> new Row(rs.getTimestamp(1).toInstant(), rs.getString(2), rs.getString(3), (Integer) rs.getObject(4),
                            rs.getInt(5), (Integer) rs.getObject(6), (Integer) rs.getObject(7)),
                    Timestamp.from(now.minus(Duration.ofHours(24))));
            Map<LocalDate, int[]> agg = new LinkedHashMap<>();
            Map<LocalDate, long[]> db = new HashMap<>();
            jdbc.query("SELECT checked_at, overall, errors, db_ms FROM health_samples WHERE checked_at >= ?", rs -> {
                LocalDate d = rs.getTimestamp(1).toInstant().atZone(zone).toLocalDate();
                int[] a = agg.computeIfAbsent(d, k -> new int[4]);
                a[0]++;
                String o = rs.getString(2);
                if (HealthMonitor.DOWN.equals(o)) {
                    a[1]++;
                } else if (HealthMonitor.DEGRADED.equals(o)) {
                    a[2]++;
                }
                a[3] += rs.getInt(3);
                Object ms = rs.getObject(4);
                if (ms != null) {
                    long[] x = db.computeIfAbsent(d, k -> new long[2]);
                    x[0] += ((Number) ms).longValue();
                    x[1]++;
                }
            }, Timestamp.from(now.atZone(zone).toLocalDate().minusDays(6).atStartOfDay(zone).toInstant()));
            int total7 = 0;
            int down7 = 0;
            int up7 = 0;
            for (var e : agg.entrySet()) {
                int[] a = e.getValue();
                long[] x = db.get(e.getKey());
                days.add(new Day(e.getKey(), pct(a[0] - a[1], a[0]), a[1], a[2], a[3], x == null || x[1] == 0 ? null : (int) (x[0] / x[1]), a[0]));
                total7 += a[0];
                down7 += a[1];
                up7 += a[0] - a[1] - a[2];
            }
            u7 = new Uptime(pct(total7 - down7, total7), pct(up7, total7), total7);
            incidents = jdbc.query("SELECT id, component, severity, title, detail, started_at, last_seen_at, resolved_at, checks, acknowledged_at "
                            + "FROM system_incidents ORDER BY (resolved_at IS NULL) DESC, started_at DESC LIMIT 40",
                    (rs, i) -> {
                        Instant start = rs.getTimestamp("started_at").toInstant();
                        Timestamp res = rs.getTimestamp("resolved_at");
                        Instant end = res == null ? now : res.toInstant();
                        return new IncidentView(rs.getLong("id"), rs.getString("component"), rs.getString("severity"), rs.getString("title"),
                                rs.getString("detail"), start, rs.getTimestamp("last_seen_at").toInstant(), res == null ? null : res.toInstant(),
                                rs.getInt("checks"), rs.getTimestamp("acknowledged_at") != null, Duration.between(start, end).toMinutes());
                    });
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM system_incidents WHERE started_at >= ?", Integer.class,
                    Timestamp.from(now.minus(Duration.ofDays(7))));
            incidents7d = n == null ? 0 : n;
        } catch (RuntimeException e) {
            // Base indisponible : l'écran montre l'état en mémoire (contrôle en cours et incidents ouverts).
            incidents = new ArrayList<>(summary.openIncidents());
        }

        int total = rows.size();
        int notDown = (int) rows.stream().filter(r -> !HealthMonitor.DOWN.equals(r.overall())).count();
        int healthy = (int) rows.stream().filter(r -> HealthMonitor.UP.equals(r.overall())).count();
        Uptime u24 = new Uptime(pct(notDown, total), pct(healthy, total), total);

        Map<String, int[]> comp = new LinkedHashMap<>();
        for (Row r : rows) {
            monitor.parse(r.components()).forEach((k, v) -> {
                int[] a = comp.computeIfAbsent(k, x -> new int[2]);
                a[0]++;
                if (!HealthMonitor.DOWN.equals(v)) {
                    a[1]++;
                }
            });
        }
        Map<String, Double> compUptime = new LinkedHashMap<>();
        comp.forEach((k, a) -> compUptime.put(k, pct(a[1], a[0])));

        // 96 tranches de 15 minutes : le pire état relevé dans chaque tranche, null quand aucun contrôle n'a eu lieu.
        Instant start = now.minus(Duration.ofHours(24));
        List<Bucket> timeline = new ArrayList<>();
        String[] worst = new String[96];
        for (Row r : rows) {
            int i = (int) (Duration.between(start, r.at()).toMinutes() / 15);
            if (i >= 0 && i < 96) {
                worst[i] = worst[i] == null ? r.overall() : HealthMonitor.worst(worst[i], r.overall());
            }
        }
        for (int i = 0; i < 96; i++) {
            timeline.add(new Bucket(start.plus(Duration.ofMinutes(15L * i)), worst[i]));
        }

        List<Hour> hours = new ArrayList<>();
        Instant h0 = now.minus(Duration.ofHours(23)).atZone(zone).withMinute(0).withSecond(0).withNano(0).toInstant();
        for (int h = 0; h < 24; h++) {
            Instant from = h0.plus(Duration.ofHours(h));
            Instant to = from.plus(Duration.ofHours(1));
            List<Row> in = rows.stream().filter(r -> !r.at().isBefore(from) && r.at().isBefore(to)).toList();
            var dbs = in.stream().map(Row::dbMs).filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).summaryStatistics();
            var heap = in.stream().map(Row::heap).filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).max();
            var cpu = in.stream().map(Row::cpu).filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).max();
            hours.add(new Hour(from, dbs.getCount() == 0 ? null : (int) Math.round(dbs.getAverage()), dbs.getCount() == 0 ? null : dbs.getMax(),
                    in.stream().mapToInt(Row::errors).sum(), heap.isPresent() ? heap.getAsInt() : null,
                    cpu.isPresent() ? cpu.getAsInt() : null, in.size()));
        }
        int errors24h = rows.stream().mapToInt(Row::errors).sum();

        var mx = ManagementFactory.getRuntimeMXBean();
        Runtime runtime = new Runtime(Instant.ofEpochMilli(mx.getStartTime()), Duration.ofMillis(mx.getUptime()).toMinutes(),
                System.getProperty("java.version"), java.lang.Runtime.getRuntime().availableProcessors(),
                java.lang.Runtime.getRuntime().maxMemory() >> 20, signals.totalErrors());

        List<Check> checks = s == null ? List.of() : s.checks();
        return new Report(summary, checks, u24, u7, compUptime, timeline, hours, days, incidents, signals.recentErrors(30), errors24h,
                incidents7d, analyse(checks, summary, hours, u24, u7, errors24h, incidents7d, days), runtime);
    }

    /** Lecture en clair de la situation, du plus urgent au plus rassurant. */
    static List<Finding> analyse(List<Check> checks, Summary summary, List<Hour> hours, Uptime u24, Uptime u7, int errors24h,
                                 int incidents7d, List<Day> days) {
        List<Finding> f = new ArrayList<>();
        for (Check c : checks) {
            if (HealthMonitor.DOWN.equals(c.status())) {
                f.add(new Finding("danger", HealthMonitor.title(c) + " : " + (c.detail() == null ? c.value() : c.detail())));
            }
        }
        for (Check c : checks) {
            if (HealthMonitor.DEGRADED.equals(c.status())) {
                f.add(new Finding("warning", HealthMonitor.title(c) + " : " + (c.detail() == null ? c.value() : c.detail())));
            }
        }
        if (!summary.openIncidents().isEmpty()) {
            long longest = summary.openIncidents().stream().mapToLong(IncidentView::durationMinutes).max().orElse(0);
            f.add(new Finding("warning", summary.openIncidents().size() + " incident(s) en cours, le plus ancien depuis "
                    + HealthMonitor.human(Duration.ofMinutes(longest)) + "."));
        }
        // Tendance du temps de réponse de la base : les 6 dernières heures comparées aux 18 précédentes.
        double recent = avg(hours.subList(Math.max(0, hours.size() - 6), hours.size()));
        double before = avg(hours.subList(0, Math.max(0, hours.size() - 6)));
        if (recent > 0 && before > 0 && recent > before * 2 && recent > 50) {
            f.add(new Finding("warning", String.format(java.util.Locale.FRENCH,
                    "La base de données ralentit : %.0f ms en moyenne sur 6 h contre %.0f ms auparavant.", recent, before)));
        }
        int errRecent = hours.subList(Math.max(0, hours.size() - 3), hours.size()).stream().mapToInt(Hour::errors).sum();
        if (errRecent >= 10) {
            f.add(new Finding("warning", errRecent + " erreurs serveur sur les 3 dernières heures : consultez la liste des erreurs ci-dessous."));
        } else if (errors24h > 0) {
            f.add(new Finding("info", errors24h + " erreur(s) serveur sur 24 h."));
        }
        Hour peakCpu = hours.stream().filter(h -> h.cpuMax() != null).max(java.util.Comparator.comparingInt(Hour::cpuMax)).orElse(null);
        if (peakCpu != null && peakCpu.cpuMax() >= 85) {
            f.add(new Finding("info", "Pic de charge du processeur à " + peakCpu.cpuMax() + " % dans les dernières 24 h."));
        }
        long gaps = hours.stream().filter(h -> h.samples() == 0).count();
        if (gaps > 0 && u24.samples() > 0) {
            f.add(new Finding("info", gaps + " heure(s) sans aucun contrôle sur 24 h : serveur arrêté ou en veille pendant ces périodes."));
        }
        if (u7.samples() > 0) {
            Day worstDay = days.stream().min(java.util.Comparator.comparingDouble(Day::available)).orElse(null);
            if (worstDay != null && worstDay.available() < 99) {
                f.add(new Finding("info", String.format(java.util.Locale.FRENCH, "Jour le moins disponible de la semaine : %s (%.1f %%).",
                        worstDay.day(), worstDay.available())));
            }
        }
        if (f.stream().noneMatch(x -> "danger".equals(x.level()) || "warning".equals(x.level()))) {
            f.add(0, new Finding("ok", u24.samples() == 0 ? "Tous les contrôles sont au vert. L'historique se remplit à chaque contrôle (toutes les minutes)."
                    : String.format(java.util.Locale.FRENCH, "Tout fonctionne normalement. Disponibilité : %.2f %% sur 24 h, %.2f %% sur 7 jours ; %d incident(s) en 7 jours.",
                    u24.available(), u7.available(), incidents7d)));
        }
        return f;
    }

    private static double avg(List<Hour> hs) {
        return hs.stream().map(Hour::dbAvgMs).filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).average().orElse(0);
    }

    private static double pct(int part, int total) {
        return total == 0 ? 100.0 : Math.round(10000.0 * part / total) / 100.0;
    }
}
