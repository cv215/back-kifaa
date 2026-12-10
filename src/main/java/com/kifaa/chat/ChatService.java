package com.kifaa.chat;

import com.kifaa.notification.push.WebPushService;
import com.kifaa.shared.audit.AuditService;
import com.kifaa.shared.error.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Messagerie façon WhatsApp.
 * <ul>
 *   <li>DIRECT : deux comptes. Clients, fournisseurs et entreprises s'écrivent entre eux (par ID utilisateur KIFAA) ;
 *       ils ne peuvent pas ouvrir une discussion avec le personnel, mais répondent si le personnel leur écrit.
 *       Le personnel ouvre une discussion directe avec n'importe quel compte s'il a la permission CHAT_ANYONE.</li>
 *   <li>SUPPORT : un utilisateur et l'équipe du service client (permission SUPPORT_CHAT), qui peut aussi l'initier.
 *       L'utilisateur voit « Service client KIFAA » ; l'équipe voit quel agent a répondu.</li>
 * </ul>
 * Accusés de lecture (✓✓), blocage d'un compte, limite d'envoi, notification push au destinataire.
 * Les messages du personnel sont tracés dans le journal d'audit (sans leur contenu).
 */
@Service
public class ChatService {

    public static final int MAX_BODY = 2000;
    static final int MAX_PER_MINUTE = 20;
    static final long ONLINE_SECONDS = 180;
    private static final long TEAM = 0L;
    private static final Logger log = LoggerFactory.getLogger(ChatService.class);

    /** Qui agit : identifiant et droits (calculés à partir du jeton). */
    public record Actor(Long id, boolean staff, boolean support, boolean anyone) {
    }

    public record Party(String userCode, String name, String kind, boolean hasPhoto, boolean online, Instant lastSeenAt) {
    }

    public record ConversationView(Long id, String kind, Party other, String lastPreview, Instant lastMessageAt,
                                   boolean lastFromMe, long unread, boolean blockedByMe, boolean canWrite) {
    }

    public record MessageView(Long id, boolean mine, String senderName, String body, Instant createdAt, boolean read) {
    }

    public record Thread(ConversationView conversation, List<MessageView> messages, boolean hasMore) {
    }

    public record Unread(long mine, long support) {
    }

    private record Conv(Long id, String kind, Long a, Long b, Instant lastAt, Long lastSender, String preview, Instant createdAt) {
    }

    private record Account(Long id, String code, String type, String status, String first, String last, String company,
                           boolean hasPhoto, Instant lastSeen) {
    }

    private final JdbcTemplate jdbc;
    private final WebPushService push;
    private final AuditService audit;

    public ChatService(JdbcTemplate jdbc, WebPushService push, AuditService audit) {
        this.jdbc = jdbc;
        this.push = push;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- ouverture

    /** Discussion directe avec le compte `userCode` (créée si besoin). */
    @Transactional
    public ConversationView openDirect(Actor me, String userCode) {
        Account target = accountByCode(userCode);
        if (target == null || target.id().equals(me.id())) {
            throw BusinessException.notFound("CHAT_RECIPIENT_NOT_FOUND", "No active account with this ID");
        }
        long lo = Math.min(me.id(), target.id());
        long hi = Math.max(me.id(), target.id());
        String key = "D:" + lo + ":" + hi;
        Conv existing = convByKey(key);
        if (existing == null) {
            boolean targetStaff = "STAFF".equals(target.type());
            if (!"ACTIVE".equals(target.status())) {
                throw BusinessException.notFound("CHAT_RECIPIENT_NOT_FOUND", "No active account with this ID");
            }
            if (me.staff() && !me.anyone()) {
                throw BusinessException.forbidden("CHAT_NOT_ALLOWED", "Not allowed to start this conversation");
            }
            if (!me.staff() && targetStaff) {
                throw BusinessException.forbidden("CHAT_USE_SUPPORT", "Use the customer service conversation");
            }
            jdbc.update("INSERT IGNORE INTO chat_conversations (kind, pair_key, user_a_id, user_b_id, created_by, created_at) "
                    + "VALUES ('DIRECT', ?, ?, ?, ?, UTC_TIMESTAMP(6))", key, lo, hi, me.id());
            existing = convByKey(key);
            if (me.staff()) {
                audit.log(me.id(), "CHAT_DIRECT_OPENED", "ChatConversation", existing.id(), "with=" + target.code());
            }
        }
        return view(existing, me);
    }

    /** Discussion de l'utilisateur avec le service client (une seule par utilisateur). */
    @Transactional
    public ConversationView openSupport(Actor me) {
        if (me.staff()) {
            throw BusinessException.badRequest("CHAT_STAFF_SUPPORT", "Staff use the customer service inbox");
        }
        return view(supportConvFor(me.id(), me.id()), me);
    }

    /** Le service client écrit en premier à un client, fournisseur ou entreprise. */
    @Transactional
    public ConversationView startSupportWith(Actor me, String userCode) {
        requireSupport(me);
        Account target = accountByCode(userCode);
        if (target == null || "STAFF".equals(target.type())) {
            throw BusinessException.notFound("CHAT_RECIPIENT_NOT_FOUND", "No active account with this ID");
        }
        Conv c = supportConvFor(target.id(), me.id());
        audit.log(me.id(), "SUPPORT_CHAT_OPENED", "ChatConversation", c.id(), "with=" + target.code());
        return view(c, me);
    }

    private Conv supportConvFor(Long customerId, Long createdBy) {
        String key = "S:" + customerId;
        Conv c = convByKey(key);
        if (c == null) {
            jdbc.update("INSERT IGNORE INTO chat_conversations (kind, pair_key, user_a_id, created_by, created_at) "
                    + "VALUES ('SUPPORT', ?, ?, ?, UTC_TIMESTAMP(6))", key, customerId, createdBy);
            c = convByKey(key);
        }
        return c;
    }

    // ---------------------------------------------------------------- listes

    @Transactional(readOnly = true)
    public List<ConversationView> mine(Actor me) {
        List<Conv> list = jdbc.query("SELECT * FROM chat_conversations c WHERE (c.kind = 'DIRECT' AND (c.user_a_id = ? OR c.user_b_id = ?)) "
                + "OR (c.kind = 'SUPPORT' AND c.user_a_id = ?) ORDER BY COALESCE(c.last_message_at, c.created_at) DESC LIMIT 300",
                ChatService::conv, me.id(), me.id(), me.id());
        return views(list, me);
    }

    /** Boîte du service client : toutes les discussions SUPPORT (recherche par ID, nom ou e-mail). */
    @Transactional(readOnly = true)
    public List<ConversationView> supportInbox(Actor me, String q, boolean unreadOnly) {
        requireSupport(me);
        String like = q == null || q.isBlank() ? null : "%" + q.trim().toLowerCase().replace("%", "") + "%";
        List<Conv> list = jdbc.query("SELECT c.* FROM chat_conversations c JOIN users u ON u.id = c.user_a_id "
                + "LEFT JOIN user_profiles p ON p.user_id = u.id WHERE c.kind = 'SUPPORT' AND c.last_message_id IS NOT NULL "
                + (like == null ? "" : "AND (LOWER(u.user_code) LIKE ? OR LOWER(u.email) LIKE ? OR LOWER(CONCAT(p.first_name, ' ', p.last_name)) LIKE ?) ")
                + "ORDER BY c.last_message_at DESC LIMIT 300",
                ChatService::conv, like == null ? new Object[0] : new Object[] {like, like, like});
        List<ConversationView> out = views(list, me);
        return unreadOnly ? out.stream().filter(v -> v.unread() > 0).toList() : out;
    }

    @Transactional(readOnly = true)
    public Unread unread(Actor me) {
        Long mine = jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id "
                + "LEFT JOIN chat_reads r ON r.conversation_id = c.id AND r.reader_id = ? "
                + "WHERE ((c.kind = 'DIRECT' AND (c.user_a_id = ? OR c.user_b_id = ?)) OR (c.kind = 'SUPPORT' AND c.user_a_id = ?)) "
                + "AND m.sender_user_id <> ? AND m.id > COALESCE(r.last_read_message_id, 0)", Long.class,
                me.id(), me.id(), me.id(), me.id(), me.id());
        long support = 0;
        if (me.support()) {
            support = jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id "
                    + "LEFT JOIN chat_reads r ON r.conversation_id = c.id AND r.reader_id = 0 "
                    + "WHERE c.kind = 'SUPPORT' AND m.sender_user_id = c.user_a_id AND m.id > COALESCE(r.last_read_message_id, 0)", Long.class);
        }
        return new Unread(mine == null ? 0 : mine, support);
    }

    // ---------------------------------------------------------------- messages

    /** Messages après `after` (nouveaux) ou avant `before` (plus anciens) ; marque la discussion comme lue. */
    @Transactional
    public Thread thread(Actor me, Long conversationId, Long after, Long before) {
        Conv c = accessible(me, conversationId);
        int limit = 50;
        List<Map<String, Object>> rows;
        if (after != null) {
            rows = jdbc.queryForList("SELECT * FROM chat_messages WHERE conversation_id = ? AND id > ? ORDER BY id ASC LIMIT 200", c.id(), after);
        } else {
            rows = new ArrayList<>(jdbc.queryForList("SELECT * FROM chat_messages WHERE conversation_id = ? AND id < ? ORDER BY id DESC LIMIT ?",
                    c.id(), before == null ? Long.MAX_VALUE : before, limit + 1));
            java.util.Collections.reverse(rows);
        }
        boolean hasMore = after == null && rows.size() > limit;
        if (hasMore) {
            rows = rows.subList(1, rows.size());
        }
        long reader = readerId(c, me);
        if (!rows.isEmpty()) {
            long last = ((Number) rows.get(rows.size() - 1).get("id")).longValue();
            markRead(c.id(), reader, last);
        }
        long otherRead = lastRead(c.id(), otherReaderId(c, me));
        Map<Long, String> names = new HashMap<>();
        List<MessageView> out = new ArrayList<>();
        for (Map<String, Object> m : rows) {
            long id = ((Number) m.get("id")).longValue();
            long sender = ((Number) m.get("sender_user_id")).longValue();
            boolean mine = mySide(c, me, sender);
            String senderName = null;
            if ("SUPPORT".equals(c.kind()) && me.staff() && sender != c.a()) {
                senderName = names.computeIfAbsent(sender, s -> {
                    Account a = account(s);
                    return a == null ? "?" : a.first();
                });
            }
            out.add(new MessageView(id, mine, senderName, (String) m.get("body"), utc(m.get("created_at")), mine && id <= otherRead));
        }
        return new Thread(view(c, me), out, hasMore);
    }

    @Transactional
    public MessageView send(Actor me, Long conversationId, String text) {
        Conv c = accessible(me, conversationId);
        String body = text == null ? "" : text.strip();
        if (body.isEmpty()) {
            throw BusinessException.badRequest("MESSAGE_EMPTY", "Empty message");
        }
        if (body.length() > MAX_BODY) {
            throw BusinessException.badRequest("MESSAGE_TOO_LONG", "Message too long");
        }
        Long recent = jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE sender_user_id = ? "
                + "AND created_at > UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE", Long.class, me.id());
        if (recent != null && recent >= MAX_PER_MINUTE) {
            throw new BusinessException("CHAT_TOO_FAST", HttpStatus.TOO_MANY_REQUESTS, "Too many messages, wait a moment");
        }
        Long otherId = null;
        if ("DIRECT".equals(c.kind())) {
            otherId = c.a().equals(me.id()) ? c.b() : c.a();
            if (blocked(me.id(), otherId)) {
                throw BusinessException.conflict("CHAT_YOU_BLOCKED", "You blocked this account");
            }
            if (blocked(otherId, me.id())) {
                throw BusinessException.conflict("CHAT_BLOCKED", "This account does not accept your messages");
            }
            Account other = account(otherId);
            if (other == null || !"ACTIVE".equals(other.status())) {
                throw BusinessException.conflict("CHAT_RECIPIENT_UNAVAILABLE", "This account is no longer available");
            }
        } else if (!c.a().equals(me.id())) {
            otherId = c.a(); // le service client écrit à l'utilisateur
        }
        jdbc.update("INSERT INTO chat_messages (conversation_id, sender_user_id, body, created_at) VALUES (?, ?, ?, UTC_TIMESTAMP(6))",
                c.id(), me.id(), body);
        Long id = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        String preview = body.length() > 120 ? body.substring(0, 119) + "…" : body;
        jdbc.update("UPDATE chat_conversations SET last_message_at = UTC_TIMESTAMP(6), last_message_id = ?, last_sender_id = ?, "
                + "last_preview = ? WHERE id = ?", id, me.id(), preview.replaceAll("\\s+", " "), c.id());
        markRead(c.id(), readerId(c, me), id);
        if (me.staff()) {
            audit.log(me.id(), "SUPPORT".equals(c.kind()) ? "SUPPORT_CHAT_REPLY" : "CHAT_MESSAGE_SENT", "ChatConversation", c.id(),
                    otherId == null ? null : "to=" + codeOf(otherId));
        }
        if (otherId != null) {
            notifyRecipient(c, me, otherId, preview);
        }
        Instant now = jdbc.queryForObject("SELECT created_at FROM chat_messages WHERE id = ?", (rs, i) -> utc(rs.getObject(1)), id);
        return new MessageView(id, true, null, body, now, false);
    }

    @Transactional
    public void block(Actor me, Long conversationId, boolean on) {
        Conv c = accessible(me, conversationId);
        if (!"DIRECT".equals(c.kind())) {
            throw BusinessException.badRequest("CHAT_BLOCK_NOT_ALLOWED", "Only direct conversations");
        }
        Long other = c.a().equals(me.id()) ? c.b() : c.a();
        Account o = account(other);
        if (on && o != null && "STAFF".equals(o.type())) {
            throw BusinessException.badRequest("CHAT_BLOCK_NOT_ALLOWED", "KIFAA staff cannot be blocked");
        }
        if (on) {
            jdbc.update("INSERT IGNORE INTO chat_blocks (blocker_id, blocked_id, created_at) VALUES (?, ?, UTC_TIMESTAMP(6))", me.id(), other);
        } else {
            jdbc.update("DELETE FROM chat_blocks WHERE blocker_id = ? AND blocked_id = ?", me.id(), other);
        }
    }

    // ---------------------------------------------------------------- outils

    private void notifyRecipient(Conv c, Actor me, Long recipient, String preview) {
        try {
            String title;
            if ("SUPPORT".equals(c.kind())) {
                title = "Service client KIFAA";
            } else {
                Account s = account(me.id());
                Account r = account(recipient);
                title = s == null ? "KIFAA" : nameFor(s, r != null && "STAFF".equals(r.type()));
            }
            Account r = account(recipient);
            String base = r != null && "STAFF".equals(r.type()) ? "/admin/messages/" : "/app/messages/";
            push.sendToUser(recipient, new WebPushService.Message(title, preview, base + c.id(), "chat-" + c.id()));
        } catch (RuntimeException e) {
            log.warn("Chat push not scheduled: {}", e.getMessage());
        }
    }

    private Conv accessible(Actor me, Long id) {
        List<Conv> l = jdbc.query("SELECT * FROM chat_conversations WHERE id = ?", ChatService::conv, id);
        Conv c = l.isEmpty() ? null : l.get(0);
        boolean ok = c != null && ("DIRECT".equals(c.kind()) ? me.id().equals(c.a()) || me.id().equals(c.b())
                : me.id().equals(c.a()) || me.support());
        if (!ok) {
            throw BusinessException.notFound("CHAT_NOT_FOUND", "Conversation not found");
        }
        return c;
    }

    private void requireSupport(Actor me) {
        if (!me.support()) {
            throw BusinessException.forbidden("ACCESS_DENIED", "Customer service permission required");
        }
    }

    /** Côté de l'expéditeur : dans le service client, tous les agents sont « mon côté » pour un membre de l'équipe. */
    private static boolean mySide(Conv c, Actor me, long sender) {
        if ("SUPPORT".equals(c.kind()) && !me.id().equals(c.a())) {
            return sender != c.a();
        }
        return sender == me.id();
    }

    private static long readerId(Conv c, Actor me) {
        return "SUPPORT".equals(c.kind()) && !me.id().equals(c.a()) ? TEAM : me.id();
    }

    private static long otherReaderId(Conv c, Actor me) {
        if ("SUPPORT".equals(c.kind())) {
            return me.id().equals(c.a()) ? TEAM : c.a();
        }
        return me.id().equals(c.a()) ? c.b() : c.a();
    }

    private void markRead(Long conv, long reader, long messageId) {
        jdbc.update("INSERT INTO chat_reads (conversation_id, reader_id, last_read_message_id, updated_at) VALUES (?, ?, ?, UTC_TIMESTAMP(6)) "
                + "ON DUPLICATE KEY UPDATE last_read_message_id = GREATEST(last_read_message_id, VALUES(last_read_message_id)), "
                + "updated_at = VALUES(updated_at)", conv, reader, messageId);
    }

    private long lastRead(Long conv, long reader) {
        List<Long> l = jdbc.queryForList("SELECT last_read_message_id FROM chat_reads WHERE conversation_id = ? AND reader_id = ?",
                Long.class, conv, reader);
        return l.isEmpty() ? 0 : l.get(0);
    }

    private boolean blocked(Long blocker, Long blocked) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM chat_blocks WHERE blocker_id = ? AND blocked_id = ?", Long.class, blocker, blocked);
        return n != null && n > 0;
    }

    private List<ConversationView> views(List<Conv> list, Actor me) {
        List<ConversationView> out = new ArrayList<>(list.size());
        for (Conv c : list) {
            out.add(view(c, me));
        }
        return out;
    }

    private ConversationView view(Conv c, Actor me) {
        long reader = readerId(c, me);
        Long unread;
        if ("SUPPORT".equals(c.kind()) && reader == TEAM) {
            unread = jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE conversation_id = ? AND sender_user_id = ? AND id > ?",
                    Long.class, c.id(), c.a(), lastRead(c.id(), TEAM));
        } else {
            unread = jdbc.queryForObject("SELECT COUNT(*) FROM chat_messages WHERE conversation_id = ? AND sender_user_id <> ? AND id > ?",
                    Long.class, c.id(), me.id(), lastRead(c.id(), reader));
        }
        Party other;
        boolean blockedByMe = false;
        boolean canWrite = true;
        if ("SUPPORT".equals(c.kind())) {
            if (me.id().equals(c.a())) {
                other = new Party(null, "Service client KIFAA", "SUPPORT", false, false, null);
            } else {
                other = party(account(c.a()), true);
            }
        } else {
            Long otherId = me.id().equals(c.a()) ? c.b() : c.a();
            Account o = account(otherId);
            other = party(o, me.staff());
            blockedByMe = blocked(me.id(), otherId);
            canWrite = o != null && "ACTIVE".equals(o.status()) && !blockedByMe && !blocked(otherId, me.id());
        }
        boolean lastFromMe = c.lastSender() != null && mySide(c, me, c.lastSender());
        return new ConversationView(c.id(), c.kind(), other, c.preview(), c.lastAt() == null ? c.createdAt() : c.lastAt(),
                lastFromMe, unread == null ? 0 : unread, blockedByMe, canWrite);
    }

    /** Nom affiché : le personnel voit le nom complet ; entre utilisateurs, prénom + initiale (ou raison sociale). */
    private Party party(Account a, boolean fullName) {
        if (a == null) {
            return new Party(null, "Compte supprimé", "DELETED", false, false, null);
        }
        boolean online = a.lastSeen() != null && a.lastSeen().isAfter(Instant.now().minusSeconds(ONLINE_SECONDS));
        return new Party(a.code(), nameFor(a, fullName), a.type(), a.hasPhoto(), online, a.lastSeen());
    }

    private static String nameFor(Account a, boolean fullName) {
        if ("STAFF".equals(a.type())) {
            return (a.first() == null ? "" : a.first()) + " · Équipe KIFAA";
        }
        if ("BUSINESS".equals(a.type()) && a.company() != null && !a.company().isBlank()) {
            return a.company();
        }
        String first = a.first() == null ? "" : a.first();
        String last = a.last() == null ? "" : a.last();
        if (fullName) {
            return (first + " " + last).trim();
        }
        return last.isEmpty() ? first : first + " " + Character.toUpperCase(last.charAt(0)) + ".";
    }

    private Account account(Long id) {
        List<Account> l = jdbc.query("SELECT u.id, u.user_code, u.account_type, u.status, u.last_seen_at, p.first_name, p.last_name, "
                + "p.avatar_key, p.photo_document_id, b.company_name FROM users u LEFT JOIN user_profiles p ON p.user_id = u.id "
                + "LEFT JOIN business_profiles b ON b.user_id = u.id WHERE u.id = ?", ChatService::account, id);
        return l.isEmpty() ? null : l.get(0);
    }

    private Account accountByCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        List<Long> ids = jdbc.queryForList("SELECT id FROM users WHERE user_code = ?", Long.class, code.trim().toUpperCase());
        return ids.isEmpty() ? null : account(ids.get(0));
    }

    private String codeOf(Long id) {
        Account a = account(id);
        return a == null ? String.valueOf(id) : a.code();
    }

    private Conv convByKey(String key) {
        List<Conv> l = jdbc.query("SELECT * FROM chat_conversations WHERE pair_key = ?", ChatService::conv, key);
        return l.isEmpty() ? null : l.get(0);
    }

    private static Conv conv(ResultSet rs, int i) throws SQLException {
        long b = rs.getLong("user_b_id");
        Long bId = rs.wasNull() ? null : b;
        long s = rs.getLong("last_sender_id");
        Long sender = rs.wasNull() ? null : s;
        return new Conv(rs.getLong("id"), rs.getString("kind"), rs.getLong("user_a_id"), bId, utc(rs.getObject("last_message_at")),
                sender, rs.getString("last_preview"), utc(rs.getObject("created_at")));
    }

    private static Account account(ResultSet rs, int i) throws SQLException {
        return new Account(rs.getLong("id"), rs.getString("user_code"), rs.getString("account_type"), rs.getString("status"),
                rs.getString("first_name"), rs.getString("last_name"), rs.getString("company_name"),
                rs.getString("avatar_key") != null || rs.getObject("photo_document_id") != null, utc(rs.getObject("last_seen_at")));
    }

    /** Les dates sont stockées en UTC (comme le fait Hibernate). */
    static Instant utc(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDateTime l) {
            return l.toInstant(ZoneOffset.UTC);
        }
        if (v instanceof java.sql.Timestamp t) {
            return t.toLocalDateTime().toInstant(ZoneOffset.UTC);
        }
        if (v instanceof Instant in) {
            return in;
        }
        throw new IllegalStateException("Unexpected date type " + v.getClass());
    }
}
