package com.kifaa.leads;

import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Prospects : visiteurs non inscrits qui ont eux-mêmes laissé un e-mail et/ou un numéro WhatsApp en acceptant d'être recontactés.
 * Aucune coordonnée n'est collectée à l'insu du visiteur ; le texte accepté et la date sont conservés comme preuve ;
 * chaque e-mail contient un lien de désinscription ; un prospect désinscrit n'est plus jamais relancé.
 * Double opt-in : l'adresse e-mail doit être confirmée par la personne (lien envoyé à l'adresse) avant toute relance par e-mail.
 */
@Service
public class LeadService {

    /** Texte du consentement affiché dans le formulaire (conservé avec chaque prospect). */
    public static final String CONSENT_TEXT = "J'accepte que KIFAA me recontacte au sujet de ses services par les moyens cochés. "
            + "Je peux me désinscrire à tout moment.";
    static final int MAX_BATCH = 200;
    /** Durée de validité du lien de confirmation de l'adresse. */
    static final int CONFIRM_DAYS = 7;
    /** Nombre maximal de liens de confirmation envoyés à une même adresse (protège la personne si l'adresse a été saisie par un tiers). */
    static final int MAX_CONFIRM_SENDS = 3;
    private static final Logger log = LoggerFactory.getLogger(LeadService.class);

    public record LeadInput(String visitorId, String firstName, String email, String phone, boolean consentEmail,
                            boolean consentWhatsapp, String language, String path) {
    }

    public record LeadView(Long id, String firstName, String email, String phone, boolean consentEmail, boolean consentWhatsapp,
                           Instant consentedAt, String language, String sourcePath, Instant optedOutAt, Instant lastContactedAt,
                           int contactCount, Instant createdAt, long pageViews, Instant lastVisitAt, boolean registered,
                           Instant emailConfirmedAt, Instant emailConfirmSentAt) {
    }

    public record BatchResult(int sent, int skipped) {
    }

    private final JdbcTemplate jdbc;
    private final NotificationSender sender;
    private final AuditService audit;
    private final String siteUrl;

    public LeadService(JdbcTemplate jdbc, NotificationSender sender, AuditService audit, KifaaProperties props) {
        this.jdbc = jdbc;
        this.sender = sender;
        this.audit = audit;
        List<String> origins = props.security().corsAllowedOrigins();
        this.siteUrl = origins == null || origins.isEmpty() ? "" : origins.get(0).replaceAll("/+$", "");
    }

    // ---------------------------------------------------------------- public

    /** Enregistrement par le visiteur lui-même (formulaire « Recevoir les avantages KIFAA »). */
    @Transactional
    public void capture(LeadInput in) {
        String email = blank(in.email()) ? null : in.email().trim().toLowerCase(Locale.ROOT);
        String phone = blank(in.phone()) ? null : AuthService.normalizePhone(in.phone().trim());
        boolean ce = in.consentEmail() && email != null;
        boolean cw = in.consentWhatsapp() && phone != null;
        if (!ce && !cw) {
            throw BusinessException.badRequest("LEAD_CONSENT_REQUIRED", "Give an email or WhatsApp number and tick the matching consent");
        }
        if (email != null && !email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw BusinessException.badRequest("LEAD_EMAIL_INVALID", "Invalid email");
        }
        if (phone != null && !phone.matches("^\\+[1-9][0-9]{7,14}$")) {
            throw BusinessException.badRequest("LEAD_PHONE_INVALID", "Invalid phone number");
        }
        String visitor = blank(in.visitorId()) || in.visitorId().length() > 100 ? null
                : Hashing.sha256Hex("kifaa-visitor:" + in.visitorId().toLowerCase(Locale.ROOT));
        // Prénom saisi par un visiteur : caractères de contrôle retirés (il est inséré dans l'objet des e-mails de relance).
        String cleaned = blank(in.firstName()) ? null : in.firstName().replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
        String name = blank(cleaned) ? null : trim(cleaned, 100);
        String lang = blank(in.language()) ? null : trim(in.language(), 5);
        String path = blank(in.path()) ? null : trim(in.path().split("[?#]")[0], 160);
        List<Long> existing = jdbc.queryForList("SELECT id FROM leads WHERE (email IS NOT NULL AND email = ?) OR (phone IS NOT NULL AND phone = ?) "
                + "ORDER BY id LIMIT 1", Long.class, email, phone);
        Long id;
        if (existing.isEmpty()) {
            String unsub = Hashing.randomToken(32).substring(0, 43);
            jdbc.update("INSERT INTO leads (visitor_hash, first_name, email, phone, consent_email, consent_whatsapp, consent_text, consented_at, "
                    + "language, source_path, unsubscribe_token, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), ?, ?, ?, "
                    + "UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))", visitor, name, ce ? email : null, cw ? phone : null, ce, cw, CONSENT_TEXT, lang,
                    path, unsub);
            id = jdbc.queryForObject("SELECT id FROM leads WHERE unsubscribe_token = ?", Long.class, unsub);
        } else {
            id = existing.get(0);
            // Une nouvelle adresse annule la confirmation de l'ancienne (affectations évaluées dans l'ordre : avant le changement d'e-mail).
            // Une désinscription n'est PAS levée ici : n'importe qui peut saisir les coordonnées d'un tiers ; seule la confirmation
            // de l'e-mail (preuve que la personne contrôle l'adresse) la lève.
            jdbc.update("UPDATE leads SET "
                    + "email_confirmed_at = CASE WHEN ? AND (email IS NULL OR email <> ?) THEN NULL ELSE email_confirmed_at END, "
                    + "email_confirm_hash = CASE WHEN ? AND (email IS NULL OR email <> ?) THEN NULL ELSE email_confirm_hash END, "
                    + "email_confirm_sends = CASE WHEN ? AND (email IS NULL OR email <> ?) THEN 0 ELSE email_confirm_sends END, "
                    + "email_confirm_sent_at = CASE WHEN ? AND (email IS NULL OR email <> ?) THEN NULL ELSE email_confirm_sent_at END, "
                    + "visitor_hash = COALESCE(?, visitor_hash), first_name = COALESCE(?, first_name), "
                    + "email = CASE WHEN ? THEN ? ELSE email END, phone = CASE WHEN ? THEN ? ELSE phone END, "
                    + "consent_email = consent_email OR ?, consent_whatsapp = consent_whatsapp OR ?, consent_text = ?, "
                    + "consented_at = UTC_TIMESTAMP(6), language = COALESCE(?, language), updated_at = UTC_TIMESTAMP(6) WHERE id = ?",
                    ce, email, ce, email, ce, email, ce, email, visitor, name, ce, email, cw, phone, ce, cw, CONSENT_TEXT, lang, id);
        }
        if (ce) {
            requestConfirmation(null, id);
        }
    }

    /**
     * Envoie le lien de confirmation de l'adresse (double opt-in). Visiteur ({@code actorId} nul) : silencieux si déjà confirmé,
     * si un lien est parti il y a moins de 10 min ou après {@value #MAX_CONFIRM_SENDS} envois. Agent : mêmes règles, délai de 24 h,
     * refus explicites.
     */
    @Transactional
    public void requestConfirmation(Long actorId, Long id) {
        boolean staff = actorId != null;
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT email, consent_email, email_confirmed_at, opted_out_at, email_confirm_sends, "
                + "email_confirm_sent_at > UTC_TIMESTAMP(6) - INTERVAL " + (staff ? "24 HOUR" : "10 MINUTE") + " AS recent, first_name, language "
                + "FROM leads WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw BusinessException.notFound("LEAD_NOT_FOUND", "Not found");
        }
        Map<String, Object> r = rows.get(0);
        String email = (String) r.get("email");
        boolean consent = truthy(r.get("consent_email"));
        boolean confirmed = r.get("email_confirmed_at") != null && r.get("opted_out_at") == null;
        boolean recent = truthy(r.get("recent"));
        int sends = ((Number) r.get("email_confirm_sends")).intValue();
        String refusal = email == null || !consent ? "LEAD_NO_EMAIL_CONSENT"
                : confirmed ? "LEAD_ALREADY_CONFIRMED"
                : sends >= MAX_CONFIRM_SENDS ? "LEAD_CONFIRM_LIMIT"
                : recent ? "LEAD_CONFIRM_TOO_SOON" : null;
        if (refusal != null) {
            if (staff) {
                throw BusinessException.conflict(refusal, "Confirmation email not sent");
            }
            return;
        }
        String token = Hashing.randomToken(32);
        jdbc.update("UPDATE leads SET email_confirm_hash = ?, email_confirm_sent_at = UTC_TIMESTAMP(6), email_confirm_sends = email_confirm_sends + 1, "
                + "updated_at = UTC_TIMESTAMP(6) WHERE id = ?", Hashing.sha256Hex(token), id);
        boolean en = "en".equalsIgnoreCase(String.valueOf(r.get("language")));
        String first = r.get("first_name") == null ? "" : " " + r.get("first_name");
        String link = siteUrl + "/confirm-email?t=" + token;
        String subject = en ? "Confirm your email address – KIFAA" : "Confirmez votre adresse e-mail – KIFAA";
        String body = en
                ? "Hello" + first + ",\n\nYou (or someone using your address) asked to receive news about KIFAA. To confirm, open this link "
                        + "(valid for " + CONFIRM_DAYS + " days):\n" + link + "\n\nIf you did not make this request, ignore this message: "
                        + "you will not receive anything else from us.\n\nThe KIFAA team"
                : "Bonjour" + first + ",\n\nVous (ou quelqu'un utilisant votre adresse) avez demandé à recevoir des informations de KIFAA. "
                        + "Pour confirmer, ouvrez ce lien (valable " + CONFIRM_DAYS + " jours) :\n" + link + "\n\nSi vous n'êtes pas à l'origine "
                        + "de cette demande, ignorez ce message : vous ne recevrez rien d'autre de notre part.\n\nL'équipe KIFAA";
        try {
            sender.sendEmail(email, subject, body);
        } catch (RuntimeException e) {
            log.warn("Lead confirmation email not sent: {}", e.getMessage());
            if (staff) {
                throw BusinessException.conflict("LEAD_CONFIRM_SEND_FAILED", "Email could not be sent");
            }
        }
        if (staff) {
            audit.log(actorId, "LEAD_CONFIRM_REQUESTED", "Lead", id, null);
        }
    }

    /** Lien « Confirmer mon adresse » : l'adresse est vérifiée, une éventuelle désinscription est levée. */
    @Transactional
    public boolean confirmEmail(String token) {
        if (blank(token) || token.length() > 100) {
            return false;
        }
        return jdbc.update("UPDATE leads SET email_confirmed_at = UTC_TIMESTAMP(6), email_confirm_hash = NULL, opted_out_at = NULL, "
                + "consented_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6) WHERE email_confirm_hash = ? "
                + "AND email_confirm_sent_at >= UTC_TIMESTAMP(6) - INTERVAL " + CONFIRM_DAYS + " DAY", Hashing.sha256Hex(token.trim())) > 0;
    }

    /** Lien « se désinscrire » des e-mails : le prospect ne sera plus contacté. */
    @Transactional
    public boolean unsubscribe(String token) {
        if (blank(token) || token.length() > 64) {
            return false;
        }
        return jdbc.update("UPDATE leads SET opted_out_at = COALESCE(opted_out_at, UTC_TIMESTAMP(6)), updated_at = UTC_TIMESTAMP(6) "
                + "WHERE unsubscribe_token = ?", token) > 0;
    }

    // ---------------------------------------------------------------- console (LEADS_MANAGE)

    @Transactional(readOnly = true)
    public List<LeadView> list(String filter, String q) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        if (!blank(q)) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "") + "%";
            where.append(" AND (LOWER(l.email) LIKE ? OR l.phone LIKE ? OR LOWER(l.first_name) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
        }
        String registered = "EXISTS (SELECT 1 FROM users u WHERE (l.email IS NOT NULL AND u.email = l.email) "
                + "OR (l.phone IS NOT NULL AND u.phone = l.phone))";
        switch (filter == null ? "" : filter) {
            case "toContact" -> where.append(" AND l.opted_out_at IS NULL AND NOT ").append(registered);
            case "registered" -> where.append(" AND ").append(registered);
            case "optedOut" -> where.append(" AND l.opted_out_at IS NOT NULL");
            case "toConfirm" -> where.append(" AND l.email IS NOT NULL AND l.consent_email AND l.email_confirmed_at IS NULL");
            default -> { }
        }
        return jdbc.query("SELECT l.*, " + registered + " AS registered, "
                + "(SELECT COUNT(*) FROM site_visits v WHERE l.visitor_hash IS NOT NULL AND v.visitor_hash = l.visitor_hash) AS page_views, "
                + "(SELECT MAX(v.visited_at) FROM site_visits v WHERE l.visitor_hash IS NOT NULL AND v.visitor_hash = l.visitor_hash) AS last_visit "
                + "FROM leads l" + where + " ORDER BY l.created_at DESC LIMIT 500", LeadService::view, args.toArray());
    }

    @Transactional(readOnly = true)
    public Map<String, Long> counts() {
        Map<String, Object> r = jdbc.queryForMap("SELECT COUNT(*) total, SUM(opted_out_at IS NULL) active, SUM(opted_out_at IS NOT NULL) opted_out, "
                + "SUM(email IS NOT NULL AND consent_email AND email_confirmed_at IS NULL) to_confirm, "
                + "SUM(EXISTS (SELECT 1 FROM users u WHERE (l.email IS NOT NULL AND u.email = l.email) OR (l.phone IS NOT NULL AND u.phone = l.phone))) "
                + "registered FROM leads l");
        Map<String, Long> m = new LinkedHashMap<>();
        r.forEach((k, v) -> m.put(k, v == null ? 0L : ((Number) v).longValue()));
        Long visitors = jdbc.queryForObject("SELECT COUNT(DISTINCT visitor_hash) FROM site_visits WHERE authenticated = FALSE "
                + "AND visited_at >= UTC_TIMESTAMP(6) - INTERVAL 30 DAY", Long.class);
        m.put("anonymousVisitors30d", visitors == null ? 0 : visitors);
        return m;
    }

    /**
     * Relance par e-mail. Seuls les prospects ayant accepté l'e-mail, non désinscrits et pas encore inscrits la reçoivent.
     * {prenom} est remplacé par le prénom ; un lien de désinscription est ajouté à la fin.
     */
    @Transactional
    public BatchResult sendEmail(Long actorId, List<Long> ids, String subject, String body) {
        if (ids == null || ids.isEmpty() || ids.size() > MAX_BATCH) {
            throw BusinessException.badRequest("LEAD_BATCH_INVALID", "Select between 1 and " + MAX_BATCH + " contacts");
        }
        int sent = 0;
        int skipped = 0;
        for (Long id : ids) {
            List<LeadView> l = jdbc.query("SELECT l.*, FALSE AS registered, 0 AS page_views, NULL AS last_visit FROM leads l WHERE id = ?",
                    LeadService::view, id);
            if (l.isEmpty()) {
                skipped++;
                continue;
            }
            LeadView lead = l.get(0);
            // Double opt-in : aucune relance tant que la personne n'a pas confirmé elle-même son adresse.
            if (!lead.consentEmail() || lead.email() == null || lead.emailConfirmedAt() == null || lead.optedOutAt() != null || isRegistered(lead)) {
                skipped++;
                continue;
            }
            String token = jdbc.queryForObject("SELECT unsubscribe_token FROM leads WHERE id = ?", String.class, id);
            String text = personalize(body, lead) + "\n\n—\nVous recevez ce message car vous avez accepté d'être recontacté par KIFAA. "
                    + "Pour ne plus rien recevoir : " + siteUrl + "/unsubscribe?t=" + token;
            try {
                sender.sendEmail(lead.email(), personalize(subject, lead), text);
                jdbc.update("INSERT INTO lead_contacts (lead_id, channel, subject, sent_by, sent_at) VALUES (?, 'EMAIL', ?, ?, UTC_TIMESTAMP(6))",
                        id, trim(subject, 200), actorId);
                jdbc.update("UPDATE leads SET last_contacted_at = UTC_TIMESTAMP(6), contact_count = contact_count + 1 WHERE id = ?", id);
                sent++;
            } catch (RuntimeException e) {
                log.warn("Lead email not sent: {}", e.getMessage());
                skipped++;
            }
        }
        audit.log(actorId, "LEADS_EMAILED", "Lead", null, "sent=" + sent + " skipped=" + skipped + " subject=" + trim(subject, 120));
        return new BatchResult(sent, skipped);
    }

    /**
     * Relance WhatsApp : lien « click to chat » (wa.me) avec le message prérempli, ouvert par l'agent dans WhatsApp.
     * L'envoi automatique nécessiterait l'API WhatsApp Business (prestataire non choisi).
     */
    @Transactional
    public String whatsappLink(Long actorId, Long id, String message) {
        List<LeadView> l = jdbc.query("SELECT l.*, FALSE AS registered, 0 AS page_views, NULL AS last_visit FROM leads l WHERE id = ?",
                LeadService::view, id);
        if (l.isEmpty()) {
            throw BusinessException.notFound("LEAD_NOT_FOUND", "Not found");
        }
        LeadView lead = l.get(0);
        if (!lead.consentWhatsapp() || lead.phone() == null || lead.optedOutAt() != null) {
            throw BusinessException.conflict("LEAD_NO_WHATSAPP_CONSENT", "This contact did not accept WhatsApp messages or unsubscribed");
        }
        jdbc.update("INSERT INTO lead_contacts (lead_id, channel, subject, sent_by, sent_at) VALUES (?, 'WHATSAPP', NULL, ?, UTC_TIMESTAMP(6))",
                id, actorId);
        jdbc.update("UPDATE leads SET last_contacted_at = UTC_TIMESTAMP(6), contact_count = contact_count + 1 WHERE id = ?", id);
        audit.log(actorId, "LEAD_WHATSAPP", "Lead", id, null);
        String text = personalize(message, lead) + "\n\n(Répondez STOP pour ne plus recevoir de messages.)";
        return "https://wa.me/" + lead.phone().replace("+", "") + "?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    /** Désinscription notée par l'agent (ex. réponse STOP sur WhatsApp). */
    @Transactional
    public void optOut(Long actorId, Long id) {
        if (jdbc.update("UPDATE leads SET opted_out_at = COALESCE(opted_out_at, UTC_TIMESTAMP(6)), updated_at = UTC_TIMESTAMP(6) WHERE id = ?", id) == 0) {
            throw BusinessException.notFound("LEAD_NOT_FOUND", "Not found");
        }
        audit.log(actorId, "LEAD_OPTED_OUT", "Lead", id, "by staff");
    }

    /** Effacement à la demande de la personne. */
    @Transactional
    public void delete(Long actorId, Long id) {
        if (jdbc.update("DELETE FROM leads WHERE id = ?", id) == 0) {
            throw BusinessException.notFound("LEAD_NOT_FOUND", "Not found");
        }
        audit.log(actorId, "LEAD_DELETED", "Lead", id, null);
    }

    // ---------------------------------------------------------------- outils

    private boolean isRegistered(LeadView l) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE (? IS NOT NULL AND email = ?) OR (? IS NOT NULL AND phone = ?)",
                Long.class, l.email(), l.email(), l.phone(), l.phone());
        return n != null && n > 0;
    }

    private static String personalize(String text, LeadView l) {
        String name = l.firstName() == null ? "" : l.firstName();
        return (text == null ? "" : text).replace("{prenom}", name).replace("{firstName}", name).replace("  ", " ");
    }

    private static LeadView view(ResultSet rs, int i) throws SQLException {
        return new LeadView(rs.getLong("id"), rs.getString("first_name"), rs.getString("email"), rs.getString("phone"),
                rs.getBoolean("consent_email"), rs.getBoolean("consent_whatsapp"), utc(rs.getObject("consented_at")),
                rs.getString("language"), rs.getString("source_path"), utc(rs.getObject("opted_out_at")),
                utc(rs.getObject("last_contacted_at")), rs.getInt("contact_count"), utc(rs.getObject("created_at")),
                rs.getLong("page_views"), utc(rs.getObject("last_visit")), rs.getBoolean("registered"),
                utc(rs.getObject("email_confirmed_at")), utc(rs.getObject("email_confirm_sent_at")));
    }

    private static Instant utc(Object v) {
        if (v instanceof LocalDateTime l) {
            return l.toInstant(ZoneOffset.UTC);
        }
        if (v instanceof java.sql.Timestamp t) {
            return t.toLocalDateTime().toInstant(ZoneOffset.UTC);
        }
        return null;
    }

    private static boolean truthy(Object v) {
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
