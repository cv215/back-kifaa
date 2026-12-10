package com.kifaa.chat;

import com.kifaa.chat.ChatService.Party;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.config.KifaaProperties;
import com.kifaa.shared.crypto.Hashing;
import com.kifaa.shared.error.BusinessException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service client pour les visiteurs non inscrits (page Contact) : discussion façon WhatsApp sans compte.
 * <ul>
 *   <li>Le visiteur donne son prénom (e-mail et téléphone facultatifs) ; il reçoit un jeton secret gardé dans son navigateur.
 *       Seule l'empreinte SHA-256 du jeton est enregistrée.</li>
 *   <li>Le personnel ayant la permission SUPPORT_CHAT répond depuis la console (onglet « Visiteurs »).</li>
 *   <li>Si le visiteur l'a demandé (case cochée), il est prévenu par e-mail d'une réponse quand il n'est pas sur la page.</li>
 *   <li>Anti-abus : 5 nouvelles discussions par heure et par adresse IP, 10 messages par minute, 300 messages par jour et par discussion.</li>
 * </ul>
 */
@Service
public class GuestChatService {

    public static final String SUPPORT_NAME = "Service client KIFAA";
    static final int MAX_BODY = ChatService.MAX_BODY;
    static final int MAX_CHATS_PER_IP_HOUR = 5;
    static final int MAX_PER_MINUTE = 10;
    static final int MAX_PER_DAY = 300;
    /** Le visiteur est « sur la page » s'il a interrogé le serveur dans ce délai : pas d'e-mail dans ce cas. */
    static final long PRESENT_SECONDS = 90;
    private static final Logger log = LoggerFactory.getLogger(GuestChatService.class);

    public record StartInput(String firstName, String email, String phone, boolean notifyEmail, String language, String message) {
    }

    public record GuestMessage(Long id, boolean mine, String senderName, String body, Instant createdAt, boolean read) {
    }

    /** Vue du visiteur : sa discussion et ses messages. */
    public record GuestSession(Long id, String firstName, boolean closed, List<GuestMessage> messages, boolean hasMore) {
    }

    public record Started(String token, GuestSession session) {
    }

    /** Vue du personnel : même forme que les discussions de la messagerie, avec les coordonnées laissées par le visiteur. */
    public record GuestConversation(Long id, String kind, Party other, String lastPreview, Instant lastMessageAt, boolean lastFromMe,
                                    long unread, boolean blockedByMe, boolean canWrite, String email, String phone, boolean notifyEmail) {
    }

    public record GuestThread(GuestConversation conversation, List<GuestMessage> messages, boolean hasMore) {
    }

    private record Chat(Long id, String firstName, String email, String phone, boolean notifyEmail, String language, Instant createdAt,
                        Instant lastAt, String preview, boolean lastFromStaff, Instant seenAt, long guestRead, long staffRead, Instant closedAt) {
    }

    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final NotificationSender sender;
    private final String siteUrl;

    public GuestChatService(JdbcTemplate jdbc, AuditService audit, NotificationSender sender, KifaaProperties props) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.sender = sender;
        List<String> origins = props.security().corsAllowedOrigins();
        this.siteUrl = origins == null || origins.isEmpty() ? "" : origins.get(0).replaceAll("/+$", "");
    }

    // ---------------------------------------------------------------- visiteur

    @Transactional
    public Started start(StartInput in, String ip) {
        String name = clean(in.firstName(), 60);
        if (name == null) {
            throw BusinessException.badRequest("GUEST_NAME_REQUIRED", "First name required");
        }
        String email = blank(in.email()) ? null : in.email().trim().toLowerCase(Locale.ROOT);
        if (email != null && (email.length() > 190 || !email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$"))) {
            throw BusinessException.badRequest("LEAD_EMAIL_INVALID", "Invalid email");
        }
        String phone = blank(in.phone()) ? null : AuthService.normalizePhone(in.phone().trim());
        if (phone != null && !phone.matches("^\\+[1-9][0-9]{7,14}$")) {
            throw BusinessException.badRequest("LEAD_PHONE_INVALID", "Invalid phone number");
        }
        String body = body(in.message());
        String ipHash = ip == null ? null : Hashing.sha256Hex("kifaa-guest-ip:" + ip);
        if (ipHash != null) {
            Long recent = jdbc.queryForObject("SELECT COUNT(*) FROM guest_chats WHERE ip_hash = ? AND created_at > UTC_TIMESTAMP(6) - INTERVAL 1 HOUR",
                    Long.class, ipHash);
            if (recent != null && recent >= MAX_CHATS_PER_IP_HOUR) {
                throw new BusinessException("GUEST_CHAT_LIMIT", HttpStatus.TOO_MANY_REQUESTS, "Too many conversations started, try again later");
            }
        }
        String token = Hashing.randomToken(32);
        String lang = blank(in.language()) ? null : in.language().trim().substring(0, Math.min(5, in.language().trim().length()));
        jdbc.update("INSERT INTO guest_chats (token_hash, first_name, email, phone, notify_email, language, ip_hash, created_at, guest_last_seen_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))",
                Hashing.sha256Hex(token), name, email, phone, in.notifyEmail() && email != null, lang, ipHash);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        insert(id, false, null, body);
        return new Started(token, session(byId(id), null));
    }

    @Transactional
    public GuestSession guestThread(String token, Long after) {
        Chat c = byToken(token);
        jdbc.update("UPDATE guest_chats SET guest_last_seen_at = UTC_TIMESTAMP(6), guest_read_message_id = "
                + "GREATEST(guest_read_message_id, COALESCE((SELECT MAX(id) FROM guest_chat_messages WHERE chat_id = ?), 0)) WHERE id = ?", c.id(), c.id());
        return session(byId(c.id()), after);
    }

    @Transactional
    public GuestMessage guestSend(String token, String text) {
        Chat c = byToken(token);
        if (c.closedAt() != null) {
            throw BusinessException.conflict("GUEST_CHAT_CLOSED", "This conversation was closed by customer service");
        }
        String body = body(text);
        Long minute = jdbc.queryForObject("SELECT COUNT(*) FROM guest_chat_messages WHERE chat_id = ? AND from_staff = FALSE "
                + "AND created_at > UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE", Long.class, c.id());
        Long day = jdbc.queryForObject("SELECT COUNT(*) FROM guest_chat_messages WHERE chat_id = ? AND from_staff = FALSE "
                + "AND created_at > UTC_TIMESTAMP(6) - INTERVAL 1 DAY", Long.class, c.id());
        if ((minute != null && minute >= MAX_PER_MINUTE) || (day != null && day >= MAX_PER_DAY)) {
            throw new BusinessException("CHAT_TOO_FAST", HttpStatus.TOO_MANY_REQUESTS, "Too many messages, wait a moment");
        }
        Long id = insert(c.id(), false, null, body);
        jdbc.update("UPDATE guest_chats SET guest_last_seen_at = UTC_TIMESTAMP(6), guest_read_message_id = ? WHERE id = ?", id, c.id());
        return message(id);
    }

    // ---------------------------------------------------------------- personnel (SUPPORT_CHAT)

    @Transactional(readOnly = true)
    public List<GuestConversation> inbox(String q, boolean unreadOnly) {
        List<Object> args = new ArrayList<>();
        String where = " WHERE g.last_message_at IS NOT NULL";
        if (!blank(q)) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replace("%", "") + "%";
            where += " AND (LOWER(g.first_name) LIKE ? OR LOWER(g.email) LIKE ? OR g.phone LIKE ?)";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        List<Chat> chats = jdbc.query("SELECT g.* FROM guest_chats g" + where + " ORDER BY g.last_message_at DESC LIMIT 300",
                (rs, i) -> chat(rs), args.toArray());
        List<GuestConversation> out = new ArrayList<>();
        for (Chat c : chats) {
            GuestConversation v = view(c);
            if (!unreadOnly || v.unread() > 0) {
                out.add(v);
            }
        }
        return out;
    }

    @Transactional(readOnly = true)
    public long unreadForStaff() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM guest_chat_messages m JOIN guest_chats g ON g.id = m.chat_id "
                + "WHERE m.from_staff = FALSE AND m.id > g.staff_read_message_id", Long.class);
        return n == null ? 0 : n;
    }

    @Transactional
    public GuestThread staffThread(Long chatId, Long before) {
        Chat c = byIdOrThrow(chatId);
        jdbc.update("UPDATE guest_chats SET staff_read_message_id = GREATEST(staff_read_message_id, "
                + "COALESCE((SELECT MAX(id) FROM guest_chat_messages WHERE chat_id = ?), 0)) WHERE id = ?", c.id(), c.id());
        Chat fresh = byId(c.id());
        int limit = 50;
        List<Map<String, Object>> rows = new ArrayList<>(jdbc.queryForList(
                "SELECT * FROM guest_chat_messages WHERE chat_id = ? AND id < ? ORDER BY id DESC LIMIT ?",
                c.id(), before == null ? Long.MAX_VALUE : before, limit + 1));
        boolean hasMore = rows.size() > limit;
        if (hasMore) {
            rows = rows.subList(0, limit);
        }
        Collections.reverse(rows);
        Map<Long, String> names = new HashMap<>();
        List<GuestMessage> out = new ArrayList<>();
        for (Map<String, Object> m : rows) {
            long id = ((Number) m.get("id")).longValue();
            boolean staff = Boolean.TRUE.equals(m.get("from_staff")) || Integer.valueOf(1).equals(m.get("from_staff"));
            String who = staff ? names.computeIfAbsent(m.get("staff_user_id") == null ? 0L : ((Number) m.get("staff_user_id")).longValue(), this::staffName)
                    : fresh.firstName();
            out.add(new GuestMessage(id, staff, who, (String) m.get("body"), ChatService.utc(m.get("created_at")), staff && id <= fresh.guestRead()));
        }
        return new GuestThread(view(fresh), out, hasMore);
    }

    @Transactional
    public GuestMessage staffSend(Long staffId, Long chatId, String text) {
        Chat c = byIdOrThrow(chatId);
        if (c.closedAt() != null) {
            throw BusinessException.conflict("GUEST_CHAT_CLOSED", "This conversation is closed");
        }
        String body = body(text);
        Long id = insert(c.id(), true, staffId, body);
        jdbc.update("UPDATE guest_chats SET staff_read_message_id = ? WHERE id = ?", id, c.id());
        audit.log(staffId, "GUEST_CHAT_REPLY", "GuestChat", c.id(), null);
        boolean present = c.seenAt() != null && c.seenAt().isAfter(Instant.now().minusSeconds(PRESENT_SECONDS));
        if (c.notifyEmail() && c.email() != null && !present) {
            notifyByEmail(c, body);
        }
        GuestMessage m = message(id);
        return new GuestMessage(m.id(), true, null, m.body(), m.createdAt(), false);
    }

    /** Clôture : le visiteur ne peut plus écrire dans cette discussion (il peut en ouvrir une nouvelle). */
    @Transactional
    public void close(Long staffId, Long chatId) {
        Chat c = byIdOrThrow(chatId);
        jdbc.update("UPDATE guest_chats SET closed_at = COALESCE(closed_at, UTC_TIMESTAMP(6)) WHERE id = ?", c.id());
        audit.log(staffId, "GUEST_CHAT_CLOSED", "GuestChat", c.id(), null);
    }

    // ---------------------------------------------------------------- outils

    private void notifyByEmail(Chat c, String reply) {
        boolean en = c.language() != null && c.language().startsWith("en");
        String link = siteUrl + "/contact";
        String subject = en ? "KIFAA customer service replied to you" : "Le service client KIFAA vous a répondu";
        String text = en
                ? "Hello " + c.firstName() + ",\n\n" + reply + "\n\nTo continue the conversation, come back to " + link
                  + " from the same browser.\n\nYou receive this email because you asked to be notified of our reply."
                : "Bonjour " + c.firstName() + ",\n\n" + reply + "\n\nPour continuer la discussion, revenez sur " + link
                  + " depuis le même navigateur.\n\nVous recevez cet e-mail car vous avez demandé à être prévenu de notre réponse.";
        try {
            sender.sendEmail(c.email(), subject, text);
        } catch (RuntimeException e) {
            log.warn("Guest chat email not sent: {}", e.getMessage());
        }
    }

    private GuestSession session(Chat c, Long after) {
        List<Map<String, Object>> rows;
        boolean hasMore = false;
        if (after != null) {
            rows = jdbc.queryForList("SELECT * FROM guest_chat_messages WHERE chat_id = ? AND id > ? ORDER BY id ASC LIMIT 200", c.id(), after);
        } else {
            rows = new ArrayList<>(jdbc.queryForList("SELECT * FROM guest_chat_messages WHERE chat_id = ? ORDER BY id DESC LIMIT 101", c.id()));
            hasMore = rows.size() > 100;
            if (hasMore) {
                rows = rows.subList(0, 100);
            }
            Collections.reverse(rows);
        }
        List<GuestMessage> out = new ArrayList<>();
        for (Map<String, Object> m : rows) {
            long id = ((Number) m.get("id")).longValue();
            boolean staff = Boolean.TRUE.equals(m.get("from_staff")) || Integer.valueOf(1).equals(m.get("from_staff"));
            out.add(new GuestMessage(id, !staff, staff ? SUPPORT_NAME : null, (String) m.get("body"), ChatService.utc(m.get("created_at")),
                    !staff && id <= c.staffRead()));
        }
        return new GuestSession(c.id(), c.firstName(), c.closedAt() != null, out, hasMore);
    }

    private GuestConversation view(Chat c) {
        Long unread = jdbc.queryForObject("SELECT COUNT(*) FROM guest_chat_messages WHERE chat_id = ? AND from_staff = FALSE AND id > ?",
                Long.class, c.id(), c.staffRead());
        boolean online = c.seenAt() != null && c.seenAt().isAfter(Instant.now().minusSeconds(ChatService.ONLINE_SECONDS));
        Party p = new Party(null, c.firstName(), "GUEST", false, online, c.seenAt());
        return new GuestConversation(c.id(), "GUEST", p, c.preview(), c.lastAt(), c.lastFromStaff(), unread == null ? 0 : unread, false,
                c.closedAt() == null, c.email(), c.phone(), c.notifyEmail());
    }

    private Long insert(Long chatId, boolean fromStaff, Long staffId, String body) {
        jdbc.update("INSERT INTO guest_chat_messages (chat_id, from_staff, staff_user_id, body, created_at) VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6))",
                chatId, fromStaff, staffId, body);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        String preview = body.length() > 120 ? body.substring(0, 119) + "…" : body;
        jdbc.update("UPDATE guest_chats SET last_message_at = UTC_TIMESTAMP(6), last_preview = ?, last_from_staff = ? WHERE id = ?",
                preview.replaceAll("\\s+", " "), fromStaff, chatId);
        return id;
    }

    private GuestMessage message(Long id) {
        return jdbc.queryForObject("SELECT * FROM guest_chat_messages WHERE id = ?", (rs, i) -> new GuestMessage(rs.getLong("id"),
                !rs.getBoolean("from_staff"), null, rs.getString("body"), ChatService.utc(rs.getObject("created_at")), false), id);
    }

    private String staffName(Long staffId) {
        if (staffId == null || staffId == 0) {
            return SUPPORT_NAME;
        }
        List<String> l = jdbc.queryForList("SELECT first_name FROM user_profiles WHERE user_id = ?", String.class, staffId);
        return l.isEmpty() || blank(l.get(0)) ? SUPPORT_NAME : l.get(0);
    }

    private Chat byToken(String token) {
        if (blank(token) || token.length() > 128) {
            throw BusinessException.notFound("GUEST_CHAT_NOT_FOUND", "Conversation not found");
        }
        List<Chat> l = jdbc.query("SELECT * FROM guest_chats WHERE token_hash = ?", (rs, i) -> chat(rs), Hashing.sha256Hex(token));
        if (l.isEmpty()) {
            throw BusinessException.notFound("GUEST_CHAT_NOT_FOUND", "Conversation not found");
        }
        return l.get(0);
    }

    private Chat byIdOrThrow(Long id) {
        Chat c = id == null ? null : byId(id);
        if (c == null) {
            throw BusinessException.notFound("CHAT_NOT_FOUND", "Conversation not found");
        }
        return c;
    }

    private Chat byId(Long id) {
        List<Chat> l = jdbc.query("SELECT * FROM guest_chats WHERE id = ?", (rs, i) -> chat(rs), id);
        return l.isEmpty() ? null : l.get(0);
    }

    private static Chat chat(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Chat(rs.getLong("id"), rs.getString("first_name"), rs.getString("email"), rs.getString("phone"), rs.getBoolean("notify_email"),
                rs.getString("language"), ChatService.utc(rs.getObject("created_at")), ChatService.utc(rs.getObject("last_message_at")),
                rs.getString("last_preview"), rs.getBoolean("last_from_staff"), ChatService.utc(rs.getObject("guest_last_seen_at")),
                rs.getLong("guest_read_message_id"), rs.getLong("staff_read_message_id"), ChatService.utc(rs.getObject("closed_at")));
    }

    private static String body(String text) {
        String b = text == null ? "" : text.strip();
        if (b.isEmpty()) {
            throw BusinessException.badRequest("MESSAGE_EMPTY", "Empty message");
        }
        if (b.length() > MAX_BODY) {
            throw BusinessException.badRequest("MESSAGE_TOO_LONG", "Message too long");
        }
        return b;
    }

    private static String clean(String s, int max) {
        if (blank(s)) {
            return null;
        }
        String c = s.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
        return c.isEmpty() ? null : c.length() > max ? c.substring(0, max) : c;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
