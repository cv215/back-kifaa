package com.kifaa.analytics;

import com.kifaa.shared.crypto.Hashing;
import java.net.URI;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mesure d'audience anonyme du site et statistiques d'inscription.
 * <ul>
 *   <li>Aucune adresse IP ni donnée personnelle n'est conservée : le visiteur est un identifiant aléatoire
 *       généré par le navigateur, stocké haché.</li>
 *   <li>Une « visite » commence à la première page vue après 30 minutes d'inactivité.</li>
 *   <li>Pays et ville des visiteurs : seulement si un proxy de confiance les fournit dans un en-tête
 *       (ex. Cloudflare {@code CF-IPCountry}), configuré explicitement. Sinon : non déterminés, jamais devinés.</li>
 *   <li>Les inscriptions par pays et ville viennent des profils (pays et ville saisis à l'inscription).</li>
 * </ul>
 */
@Service
public class AnalyticsService {

    public static final ZoneId ZONE = ZoneId.of("Africa/Douala");
    static final Duration SESSION_GAP = Duration.ofMinutes(30);
    static final Duration DUPLICATE_GAP = Duration.ofSeconds(5);
    static final int DAILY_CAP_PER_VISITOR = 1_000;
    public static final int RETENTION_DAYS = 400;

    private static final Pattern VISITOR_ID = Pattern.compile("^[0-9a-fA-F-]{16,64}$");
    private static final Pattern BOT = Pattern.compile(
            "(?i)(bot|crawl|spider|slurp|headless|lighthouse|preview|facebookexternalhit|curl|wget|python|java/|httpclient|okhttp)");
    private static final Pattern ID_SEGMENT = Pattern.compile("^(\\d+|[0-9a-fA-F-]{20,})$");
    private static final Pattern LANG = Pattern.compile("^[a-z]{2}$");
    private static final Pattern COUNTRY = Pattern.compile("^[A-Z]{2}$");

    public record VisitInput(String visitorId, String path, String referrer, String language, String device,
                             boolean authenticated) {
    }

    private final NamedParameterJdbcTemplate jdbc;
    private final Clock clock;
    private final String countryHeader;
    private final String cityHeader;

    public AnalyticsService(NamedParameterJdbcTemplate jdbc, Clock clock,
                            @Value("${kifaa.analytics.country-header:}") String countryHeader,
                            @Value("${kifaa.analytics.city-header:}") String cityHeader) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.countryHeader = countryHeader == null ? "" : countryHeader.trim();
        this.cityHeader = cityHeader == null ? "" : cityHeader.trim();
    }

    public String countryHeader() {
        return countryHeader;
    }

    public String cityHeader() {
        return cityHeader;
    }

    public boolean geoEnabled() {
        return !countryHeader.isEmpty();
    }

    // ---------------------------------------------------------------- Enregistrement

    /** Enregistre une page vue ; ignore silencieusement robots, doublons et entrées invalides. Renvoie true si enregistrée. */
    @Transactional
    public boolean record(VisitInput in, String userAgent, String ownHost, String countryValue, String cityValue) {
        if (in == null || in.visitorId() == null || !VISITOR_ID.matcher(in.visitorId()).matches()) {
            return false;
        }
        if (userAgent == null || userAgent.isBlank() || BOT.matcher(userAgent).find()) {
            return false;
        }
        String path = normalizePath(in.path());
        if (path == null) {
            return false;
        }
        Instant now = Instant.now(clock);
        LocalDate day = LocalDate.ofInstant(now, ZONE);
        String visitor = Hashing.sha256Hex("kifaa-visitor:" + in.visitorId().toLowerCase(Locale.ROOT));
        var p = new MapSqlParameterSource("v", visitor).addValue("day", day);

        Long today = jdbc.queryForObject("SELECT COUNT(*) FROM site_visits WHERE visitor_hash = :v AND visit_day = :day", p, Long.class);
        if (today != null && today >= DAILY_CAP_PER_VISITOR) {
            return false;
        }
        List<Map<String, Object>> last = jdbc.queryForList(
                "SELECT visited_at, path FROM site_visits WHERE visitor_hash = :v ORDER BY visited_at DESC LIMIT 1", p);
        Instant lastAt = last.isEmpty() ? null : toInstant(last.get(0).get("visited_at"));
        if (lastAt != null && path.equals(last.get(0).get("path")) && lastAt.isAfter(now.minus(DUPLICATE_GAP))) {
            return false;
        }
        boolean newSession = lastAt == null || lastAt.isBefore(now.minus(SESSION_GAP));
        String referrer = newSession ? referrerHost(in.referrer(), ownHost) : null;

        jdbc.update("""
                INSERT INTO site_visits (visited_at, visit_day, visitor_hash, new_session, new_visitor, path, referrer_host,
                                         device, language, country, city, authenticated)
                VALUES (:at, :day, :v, :ns, :nv, :path, :ref, :dev, :lang, :country, :city, :auth)""",
                p.addValue("at", Timestamp.from(now)).addValue("ns", newSession).addValue("nv", lastAt == null)
                        .addValue("path", path).addValue("ref", referrer).addValue("dev", device(in.device()))
                        .addValue("lang", language(in.language())).addValue("country", country(countryValue))
                        .addValue("city", country(countryValue) == null ? null : city(cityValue))
                        .addValue("auth", in.authenticated()));
        return true;
    }

    /** Conservation limitée des pages vues brutes. */
    @Scheduled(cron = "0 30 3 * * *", zone = "Africa/Douala")
    @Transactional
    public void purgeOld() {
        jdbc.update("DELETE FROM site_visits WHERE visit_day < :d",
                new MapSqlParameterSource("d", LocalDate.now(clock.withZone(ZONE)).minusDays(RETENTION_DAYS)));
    }

    static String normalizePath(String raw) {
        if (raw == null || raw.isBlank() || raw.charAt(0) != '/') {
            return null;
        }
        String s = raw;
        int cut = indexOfAny(s, '?', '#');
        if (cut >= 0) {
            s = s.substring(0, cut);
        }
        if (s.startsWith("/admin") || s.startsWith("/api")) {
            return null; // console interne et appels techniques : hors audience
        }
        StringBuilder out = new StringBuilder();
        for (String seg : s.split("/")) {
            if (seg.isEmpty()) {
                continue;
            }
            String clean = seg.replaceAll("[^A-Za-z0-9_.:-]", "");
            if (clean.isEmpty()) {
                continue;
            }
            out.append('/').append(ID_SEGMENT.matcher(clean).matches() ? ":id" : clean.toLowerCase(Locale.ROOT));
        }
        String r = out.isEmpty() ? "/" : out.toString();
        return r.length() > 160 ? r.substring(0, 160) : r;
    }

    static String referrerHost(String referrer, String ownHost) {
        if (referrer == null || referrer.isBlank()) {
            return null;
        }
        try {
            String host = URI.create(referrer.trim()).getHost();
            if (host == null) {
                return null;
            }
            host = host.toLowerCase(Locale.ROOT);
            if (host.startsWith("www.")) {
                host = host.substring(4);
            }
            String own = ownHost == null ? "" : ownHost.toLowerCase(Locale.ROOT).replaceFirst(":\\d+$", "").replaceFirst("^www\\.", "");
            if (host.equals(own) || host.equals("localhost") || host.equals("127.0.0.1")) {
                return null;
            }
            return host.length() > 120 ? host.substring(0, 120) : host;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String device(String d) {
        return d != null && (d.equals("MOBILE") || d.equals("TABLET")) ? d : "DESKTOP";
    }

    private static String language(String l) {
        if (l == null || l.length() < 2) {
            return null;
        }
        String two = l.substring(0, 2).toLowerCase(Locale.ROOT);
        return LANG.matcher(two).matches() ? two : null;
    }

    private static String country(String c) {
        if (c == null) {
            return null;
        }
        String v = c.trim().toUpperCase(Locale.ROOT);
        return COUNTRY.matcher(v).matches() && !v.equals("XX") && !v.equals("T1") ? v : null;
    }

    private static String city(String c) {
        if (c == null) {
            return null;
        }
        String v = c.replaceAll("\\p{Cntrl}", "").trim();
        if (v.isEmpty()) {
            return null;
        }
        return v.length() > 100 ? v.substring(0, 100) : v;
    }

    private static int indexOfAny(String s, char a, char b) {
        int i = s.indexOf(a);
        int j = s.indexOf(b);
        return i < 0 ? j : j < 0 ? i : Math.min(i, j);
    }

    // ---------------------------------------------------------------- Statistiques

    /** Tableau de bord d'audience et d'inscriptions sur les {@code days} derniers jours (aujourd'hui compris). */
    @Transactional(readOnly = true)
    public Map<String, Object> stats(int days) {
        int n = Math.max(1, Math.min(days, 366));
        Instant now = Instant.now(clock);
        LocalDate today = LocalDate.ofInstant(now, ZONE);
        LocalDate from = today.minusDays(n - 1L);
        LocalDate prevFrom = from.minusDays(n);
        LocalDate prevTo = from.minusDays(1);
        Instant since = from.atStartOfDay(ZONE).toInstant();
        Instant prevSince = prevFrom.atStartOfDay(ZONE).toInstant();

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", n);
        out.put("from", from);
        out.put("to", today);
        out.put("generatedAt", now);
        out.put("visits", visits(from, today, prevFrom, prevTo, now, since));
        out.put("signups", signups(since, prevSince, from, today));
        return out;
    }

    private Map<String, Object> visits(LocalDate from, LocalDate to, LocalDate prevFrom, LocalDate prevTo, Instant now, Instant since) {
        var p = new MapSqlParameterSource("from", from).addValue("to", to);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("geoEnabled", geoEnabled());
        v.put("current", totals(from, to));
        v.put("previous", totals(prevFrom, prevTo));
        v.put("today", totals(to, to));
        v.put("liveNow", jdbc.queryForObject(
                "SELECT COUNT(DISTINCT visitor_hash) FROM site_visits WHERE visited_at >= :t",
                new MapSqlParameterSource("t", Timestamp.from(now.minus(Duration.ofMinutes(5)))), Long.class));
        v.put("allTime", jdbc.queryForObject("SELECT COUNT(DISTINCT visitor_hash) FROM site_visits", p, Long.class));

        Map<LocalDate, long[]> daily = new TreeMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            daily.put(d, new long[4]);
        }
        jdbc.query("""
                SELECT visit_day, COUNT(DISTINCT visitor_hash) vis, SUM(new_session) ses, COUNT(*) pv
                FROM site_visits WHERE visit_day BETWEEN :from AND :to GROUP BY visit_day""", p, rs -> {
            long[] a = daily.get(rs.getDate("visit_day").toLocalDate());
            if (a != null) {
                a[0] = rs.getLong("vis");
                a[1] = rs.getLong("ses");
                a[2] = rs.getLong("pv");
            }
        });
        for (Instant at : signupInstants(since)) {
            long[] a = daily.get(LocalDate.ofInstant(at, ZONE));
            if (a != null) {
                a[3]++;
            }
        }
        List<Map<String, Object>> series = new ArrayList<>();
        daily.forEach((d, a) -> series.add(row("date", d, "visitors", a[0], "sessions", a[1], "pageViews", a[2], "signups", a[3])));
        v.put("daily", series);

        v.put("topPages", jdbc.queryForList("""
                SELECT path, COUNT(*) views, COUNT(DISTINCT visitor_hash) visitors FROM site_visits
                WHERE visit_day BETWEEN :from AND :to GROUP BY path ORDER BY views DESC, path LIMIT 15""", p));
        v.put("entryPages", jdbc.queryForList("""
                SELECT path, COUNT(*) sessions FROM site_visits
                WHERE visit_day BETWEEN :from AND :to AND new_session GROUP BY path ORDER BY sessions DESC, path LIMIT 8""", p));
        v.put("sources", jdbc.queryForList("""
                SELECT COALESCE(referrer_host, '') source, COUNT(*) sessions FROM site_visits
                WHERE visit_day BETWEEN :from AND :to AND new_session GROUP BY source ORDER BY sessions DESC LIMIT 10""", p));
        v.put("devices", jdbc.queryForList("""
                SELECT device, COUNT(DISTINCT visitor_hash) visitors FROM site_visits
                WHERE visit_day BETWEEN :from AND :to GROUP BY device ORDER BY visitors DESC""", p));
        v.put("languages", jdbc.queryForList("""
                SELECT COALESCE(language, '') language, COUNT(DISTINCT visitor_hash) visitors FROM site_visits
                WHERE visit_day BETWEEN :from AND :to GROUP BY language ORDER BY visitors DESC LIMIT 8""", p));
        v.put("countries", jdbc.queryForList("""
                SELECT country, COUNT(DISTINCT visitor_hash) visitors, SUM(new_session) sessions FROM site_visits
                WHERE visit_day BETWEEN :from AND :to AND country IS NOT NULL GROUP BY country ORDER BY visitors DESC LIMIT 50""", p));
        v.put("cities", jdbc.queryForList("""
                SELECT country, MIN(city) city, COUNT(DISTINCT visitor_hash) visitors FROM site_visits
                WHERE visit_day BETWEEN :from AND :to AND city IS NOT NULL GROUP BY country, city ORDER BY visitors DESC LIMIT 50""", p));
        v.put("unknownCountryVisitors", jdbc.queryForObject("""
                SELECT COUNT(DISTINCT visitor_hash) FROM site_visits
                WHERE visit_day BETWEEN :from AND :to AND country IS NULL""", p, Long.class));

        // Heures de fréquentation, heure locale (Afrique centrale, UTC+1 sans heure d'été).
        long[] hours = new long[24];
        jdbc.query("""
                SELECT HOUR(visited_at) h, COUNT(*) pv FROM site_visits
                WHERE visit_day BETWEEN :from AND :to GROUP BY h""", p,
                rs -> { hours[(rs.getInt("h") + 1) % 24] += rs.getLong("pv"); });
        List<Long> hourList = new ArrayList<>();
        for (long h : hours) {
            hourList.add(h);
        }
        v.put("hours", hourList);
        return v;
    }

    private Map<String, Object> totals(LocalDate from, LocalDate to) {
        return jdbc.queryForMap("""
                SELECT COUNT(DISTINCT visitor_hash) visitors, COALESCE(SUM(new_session), 0) sessions, COUNT(*) pageViews,
                       COUNT(DISTINCT CASE WHEN new_visitor THEN visitor_hash END) newVisitors,
                       COUNT(DISTINCT CASE WHEN authenticated THEN visitor_hash END) signedIn
                FROM site_visits WHERE visit_day BETWEEN :from AND :to""",
                new MapSqlParameterSource("from", from).addValue("to", to));
    }

    private static final String CLIENTS = " FROM users u JOIN user_profiles p ON p.user_id = u.id WHERE u.account_type <> 'STAFF' ";
    private static final String VERIFIED = "EXISTS (SELECT 1 FROM identity_verifications iv WHERE iv.user_id = u.id AND iv.status = 'VERIFIED')";

    private Map<String, Object> signups(Instant since, Instant prevSince, LocalDate from, LocalDate to) {
        var p = new MapSqlParameterSource("since", Timestamp.from(since)).addValue("prev", Timestamp.from(prevSince));
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("totals", jdbc.queryForMap("SELECT COUNT(*) total,"
                + " COALESCE(SUM(u.created_at >= :since), 0) period,"
                + " COALESCE(SUM(u.created_at >= :prev AND u.created_at < :since), 0) previous,"
                + " COALESCE(SUM(u.account_type = 'INDIVIDUAL'), 0) individual,"
                + " COALESCE(SUM(u.account_type = 'BUSINESS'), 0) business,"
                + " COALESCE(SUM(u.account_type = 'INDIVIDUAL' AND u.created_at >= :since), 0) periodIndividual,"
                + " COALESCE(SUM(u.account_type = 'BUSINESS' AND u.created_at >= :since), 0) periodBusiness,"
                + " COALESCE(SUM(" + VERIFIED + "), 0) verified,"
                + " COALESCE(SUM(u.email_verified), 0) contactsVerified,"
                + " COUNT(DISTINCT p.country) countries"
                + CLIENTS, p));
        String cols = "COUNT(*) total, COALESCE(SUM(u.created_at >= :since), 0) period,"
                + " COALESCE(SUM(u.account_type = 'INDIVIDUAL'), 0) individual,"
                + " COALESCE(SUM(u.account_type = 'BUSINESS'), 0) business,"
                + " COALESCE(SUM(" + VERIFIED + "), 0) verified,"
                + " MAX(u.created_at) lastSignup";
        s.put("byCountry", utc(jdbc.queryForList("SELECT p.country country, COUNT(DISTINCT TRIM(p.city)) cities, " + cols + CLIENTS
                + "GROUP BY p.country ORDER BY total DESC, country", p)));
        // La collation par défaut (utf8mb4_0900_ai_ci) regroupe « Douala », « douala » et « DOUALA ».
        s.put("byCity", utc(jdbc.queryForList("SELECT p.country country, MIN(TRIM(p.city)) city, " + cols + CLIENTS
                + "GROUP BY p.country, TRIM(p.city) ORDER BY total DESC, city LIMIT 1000", p)));
        return s;
    }

    private List<Instant> signupInstants(Instant since) {
        return jdbc.query("SELECT u.created_at" + CLIENTS + "AND u.created_at >= :since",
                new MapSqlParameterSource("since", Timestamp.from(since)), (rs, i) -> rs.getTimestamp(1).toInstant());
    }

    /** Les DATETIME sont stockés en UTC : les renvoyer comme instants (avec fuseau) pour l'affichage. */
    private static List<Map<String, Object>> utc(List<Map<String, Object>> rows) {
        rows.forEach(r -> r.replaceAll((k, v) -> v instanceof java.time.LocalDateTime || v instanceof Timestamp ? toInstant(v) : v));
        return rows;
    }

    private static Instant toInstant(Object o) {
        if (o instanceof Timestamp t) {
            return t.toInstant();
        }
        if (o instanceof java.time.LocalDateTime l) {
            return l.toInstant(java.time.ZoneOffset.UTC);
        }
        return o instanceof Instant i ? i : null;
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }
}
