package com.kifaa.chat;

import com.kifaa.chat.ChatService.Actor;
import com.kifaa.chat.ChatService.ConversationView;
import com.kifaa.chat.ChatService.MessageView;
import com.kifaa.chat.ChatService.Thread;
import com.kifaa.chat.ChatService.Unread;
import com.kifaa.identityaccess.security.AuthenticatedUser;
import com.kifaa.identityaccess.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Messagerie : discussions directes et service client (utilisateurs et personnel). */
@RestController
@RequestMapping("/api/v1/chat")
@Tag(name = "Messagerie")
public class ChatController {

    public record OpenRequest(@NotBlank @Size(max = 20) String userCode) {
    }

    public record SendRequest(@NotBlank @Size(max = ChatService.MAX_BODY) String body) {
    }

    private final ChatService chat;
    private final GuestChatService guests;
    private final JdbcTemplate jdbc;

    public ChatController(ChatService chat, GuestChatService guests, JdbcTemplate jdbc) {
        this.chat = chat;
        this.guests = guests;
        this.jdbc = jdbc;
    }

    private Actor me() {
        AuthenticatedUser u = CurrentUser.get();
        String type = jdbc.queryForObject("SELECT account_type FROM users WHERE id = ?", String.class, u.id());
        return new Actor(u.id(), "STAFF".equals(type), u.hasPermission("SUPPORT_CHAT"), u.hasPermission("CHAT_ANYONE"));
    }

    @GetMapping("/conversations")
    public List<ConversationView> mine() {
        return chat.mine(me());
    }

    /** Non-lus : mes discussions, boîte du service client (comptes) et discussions des visiteurs non inscrits. */
    public record UnreadView(long mine, long support, long guests) {
    }

    @GetMapping("/unread")
    public UnreadView unread() {
        Actor me = me();
        Unread u = chat.unread(me);
        return new UnreadView(u.mine(), u.support(), me.support() ? guests.unreadForStaff() : 0);
    }

    /** Discussion directe avec un compte, par son ID utilisateur KIFAA. */
    @PostMapping("/conversations/direct")
    public ConversationView openDirect(@Valid @RequestBody OpenRequest r) {
        return chat.openDirect(me(), r.userCode());
    }

    /** Ma discussion avec le service client. */
    @PostMapping("/conversations/support")
    public ConversationView openSupport() {
        return chat.openSupport(me());
    }

    @GetMapping("/conversations/{id}/messages")
    public Thread thread(@PathVariable Long id, @RequestParam(required = false) Long after, @RequestParam(required = false) Long before) {
        return chat.thread(me(), id, after, before);
    }

    @PostMapping("/conversations/{id}/messages")
    public MessageView send(@PathVariable Long id, @Valid @RequestBody SendRequest r) {
        return chat.send(me(), id, r.body());
    }

    @PostMapping("/conversations/{id}/block")
    public void block(@PathVariable Long id) {
        chat.block(me(), id, true);
    }

    @DeleteMapping("/conversations/{id}/block")
    public void unblock(@PathVariable Long id) {
        chat.block(me(), id, false);
    }

    // ---------- Service client (personnel avec la permission SUPPORT_CHAT) ----------

    @GetMapping("/support/inbox")
    public List<ConversationView> supportInbox(@RequestParam(required = false) String q,
                                               @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return chat.supportInbox(me(), q, unreadOnly);
    }

    /** Le service client écrit en premier à un client, fournisseur ou entreprise. */
    @PostMapping("/support/start")
    public ConversationView startSupport(@Valid @RequestBody OpenRequest r) {
        return chat.startSupportWith(me(), r.userCode());
    }

    // ---------- Visiteurs non inscrits (page Contact), réservé au service client ----------

    @GetMapping("/guests")
    @PreAuthorize("hasAuthority('SUPPORT_CHAT')")
    public List<GuestChatService.GuestConversation> guestInbox(@RequestParam(required = false) String q,
                                                                @RequestParam(defaultValue = "false") boolean unreadOnly) {
        return guests.inbox(q, unreadOnly);
    }

    @GetMapping("/guests/{id}/messages")
    @PreAuthorize("hasAuthority('SUPPORT_CHAT')")
    public GuestChatService.GuestThread guestThread(@PathVariable Long id, @RequestParam(required = false) Long before) {
        return guests.staffThread(id, before);
    }

    @PostMapping("/guests/{id}/messages")
    @PreAuthorize("hasAuthority('SUPPORT_CHAT')")
    public GuestChatService.GuestMessage guestReply(@PathVariable Long id, @Valid @RequestBody SendRequest r) {
        return guests.staffSend(CurrentUser.id(), id, r.body());
    }

    @PostMapping("/guests/{id}/close")
    @PreAuthorize("hasAuthority('SUPPORT_CHAT')")
    public void closeGuest(@PathVariable Long id) {
        guests.close(CurrentUser.id(), id);
    }
}
