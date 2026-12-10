package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kifaa.chat.ChatService;
import com.kifaa.chat.ChatService.Actor;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.service.UserSummaryAssembler;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.leads.LeadService;
import com.kifaa.leads.LeadService.LeadInput;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.error.BusinessException;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Messagerie (directe et service client), gestion fine du personnel, utilisateurs actifs, prospects. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class ChatStaffLeadsIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
    }

    @MockitoBean NotificationSender sender;
    @Autowired MockMvc mvc;
    @Autowired AuthService auth;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository sessions;
    @Autowired JwtService jwt;
    @Autowired StaffAdminService staff;
    @Autowired ChatService chat;
    @Autowired LeadService leads;
    @Autowired JdbcTemplate jdbc;

    private User newUser(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var t = auth.register(new RegisterRequest(User.AccountType.INDIVIDUAL, "Test", tag, "+2376" + (10000000 + Math.abs(suffix.hashCode() % 89999999)),
                "CM", "Douala", tag + suffix + "@example.test", "Password123", "fr", null, null, "dev-" + suffix, null, true), "127.0.0.1", "it");
        return users.findById(t.user().id()).orElseThrow();
    }

    private User newStaff(String role) {
        Long id = staff.createStaff(null, "st" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (50000000 + (int) (Math.random() * 9_000_000)), "Awa", "Agent", Set.of(role)).id();
        return users.findById(id).orElseThrow();
    }

    private String token(User u, Set<String> extraRoles, Set<String> extraPerms) {
        User fresh = users.findById(u.getId()).orElseThrow();
        var s = sessions.save(new UserSession(u.getId(), "h" + UUID.randomUUID(), "dev", "127.0.0.1", "it", Instant.now(),
                Instant.now().plusSeconds(3600)));
        var roles = new java.util.HashSet<>(UserSummaryAssembler.roleCodes(fresh));
        roles.addAll(extraRoles);
        var perms = new java.util.HashSet<>(UserSummaryAssembler.permissionCodes(fresh));
        perms.addAll(extraPerms);
        return "Bearer " + jwt.issueAccessToken(u.getId(), u.getUserCode(), s.getId(), perms, roles, false);
    }

    @Test
    void directAndSupportChat() {
        User alice = newUser("alice");
        User bob = newUser("bob");
        Actor a = new Actor(alice.getId(), false, false, false);
        Actor b = new Actor(bob.getId(), false, false, false);

        // Discussion directe par ID utilisateur, une seule par paire.
        var conv = chat.openDirect(a, bob.getUserCode());
        assertThat(chat.openDirect(b, alice.getUserCode()).id()).isEqualTo(conv.id());
        assertThat(conv.other().name()).isEqualTo("Test B."); // entre utilisateurs : prénom + initiale
        chat.send(a, conv.id(), "Bonjour Bob");
        assertThat(chat.unread(b).mine()).isEqualTo(1);
        var thread = chat.thread(b, conv.id(), null, null);
        assertThat(thread.messages()).extracting("body").containsExactly("Bonjour Bob");
        assertThat(chat.unread(b).mine()).isZero();
        assertThat(chat.thread(a, conv.id(), null, null).messages().get(0).read()).as("accusé de lecture ✓✓").isTrue();

        // Un tiers ne voit pas la discussion.
        User eve = newUser("eve");
        assertThatThrownBy(() -> chat.thread(new Actor(eve.getId(), false, false, false), conv.id(), null, null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CHAT_NOT_FOUND");

        // Blocage : Bob bloque Alice, elle ne peut plus lui écrire.
        chat.block(b, conv.id(), true);
        assertThatThrownBy(() -> chat.send(a, conv.id(), "Encore moi"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CHAT_BLOCKED");
        chat.block(b, conv.id(), false);
        chat.send(a, conv.id(), "Merci");

        // Un utilisateur ne peut pas ouvrir une discussion directe avec le personnel : il passe par le service client.
        User agent = newStaff("CHAT_AGENT");
        assertThatThrownBy(() -> chat.openDirect(a, agent.getUserCode()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CHAT_USE_SUPPORT");

        // Service client : l'utilisateur écrit, l'agent voit le message, répond ; l'utilisateur voit « Service client KIFAA ».
        Actor ag = new Actor(agent.getId(), true, true, false);
        var support = chat.openSupport(a);
        chat.send(a, support.id(), "J'ai une question sur un retrait");
        assertThat(chat.unread(ag).support()).isGreaterThanOrEqualTo(1);
        assertThat(chat.supportInbox(ag, alice.getUserCode(), false)).extracting("id").containsExactly(support.id());
        chat.thread(ag, support.id(), null, null);
        chat.send(ag, support.id(), "Bonjour, nous regardons cela.");
        var mine = chat.mine(a).stream().filter(c -> c.id().equals(support.id())).findFirst().orElseThrow();
        assertThat(mine.other().name()).isEqualTo("Service client KIFAA");
        assertThat(mine.unread()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE actor_user_id = ? AND action = 'SUPPORT_CHAT_REPLY'",
                Long.class, agent.getId())).isEqualTo(1L);

        // Le service client peut écrire en premier ; un agent sans CHAT_ANYONE ne peut pas ouvrir de discussion directe.
        assertThat(chat.startSupportWith(ag, bob.getUserCode()).kind()).isEqualTo("SUPPORT");
        assertThatThrownBy(() -> chat.openDirect(ag, bob.getUserCode()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CHAT_NOT_ALLOWED");
        // Le super administrateur (CHAT_ANYONE) écrit à n'importe qui, personnel compris ; l'agent peut lui répondre.
        User boss = newStaff("ADMIN");
        Actor su = new Actor(boss.getId(), true, true, true);
        var toAgent = chat.openDirect(su, agent.getUserCode());
        chat.send(su, toAgent.id(), "Merci pour ton travail");
        chat.send(ag, toAgent.id(), "Avec plaisir");
        // Un utilisateur ne peut pas bloquer le personnel.
        var toAlice = chat.openDirect(su, alice.getUserCode());
        assertThatThrownBy(() -> chat.block(a, toAlice.id(), true))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("CHAT_BLOCK_NOT_ALLOWED");
    }

    @Test
    void superAdminManagesStaffAccessAndSeesTheirActivity() throws Exception {
        User boss = newStaff("ADMIN");
        String su = token(boss, Set.of("SUPER_ADMIN"), Set.of("STAFF_MANAGE", "USER_MANAGE", "USER_ACTIVITY_READ"));
        User admin = newStaff("ADMIN");
        String adminToken = token(admin, Set.of(), Set.of());

        // Un administrateur ordinaire ne peut pas bloquer un autre membre du personnel.
        User agent = newStaff("VERIFICATION_AGENT");
        mvc.perform(put("/api/v1/admin/users/" + agent.getId() + "/status").header("Authorization", adminToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"SUSPENDED\",\"reason\":\"test\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUPER_ADMIN_REQUIRED"));

        // L'administrateur consulte une page : c'est tracé et visible par le super administrateur.
        mvc.perform(get("/api/v1/admin/users").header("Authorization", adminToken)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/admin/staff/" + admin.getId() + "/activity").header("Authorization", su))
                .andExpect(status().isOk()).andExpect(jsonPath("$.content[0].action").value("STAFF_VIEW"))
                .andExpect(jsonPath("$.content[0].details").value(org.hamcrest.Matchers.startsWith("GET /api/v1/admin/users")));

        // Nouveaux rôles : les sessions de l'agent sont fermées (droits appliqués tout de suite).
        String agentToken = token(agent, Set.of(), Set.of());
        mvc.perform(put("/api/v1/admin/staff/" + agent.getId() + "/roles").header("Authorization", su)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"roles\":[\"CHAT_AGENT\",\"ACTIVITY_VIEWER\"]}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/chat/unread").header("Authorization", agentToken)).andExpect(status().isUnauthorized());
        String agentToken2 = token(agent, Set.of(), Set.of());
        mvc.perform(get("/api/v1/admin/activity?window=week").header("Authorization", agentToken2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.week.total").exists());
        mvc.perform(get("/api/v1/admin/leads").header("Authorization", agentToken2)).andExpect(status().isForbidden());

        // Retrait de l'accès : compte fermé, plus aucun rôle, plus aucune session.
        mvc.perform(post("/api/v1/admin/staff/" + agent.getId() + "/remove-access").header("Authorization", su)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"départ\"}"))
                .andExpect(status().isNoContent());
        User closed = users.findById(agent.getId()).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(User.Status.CLOSED);
        mvc.perform(get("/api/v1/chat/unread").header("Authorization", agentToken2)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_roles WHERE user_id = ?", Long.class, agent.getId())).isZero();
    }

    @Test
    void leadsRequireConsentAndCanUnsubscribe() {
        Long mk = newStaff("MARKETING").getId();
        assertThatThrownBy(() -> leads.capture(new LeadInput("v-1", "Paul", "paul@example.test", null, false, false, "fr", "/")))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("LEAD_CONSENT_REQUIRED");
        leads.capture(new LeadInput("v-1", "Paul", "paul@example.test", "+237 690 00 00 01", true, true, "fr", "/pricing"));
        leads.capture(new LeadInput("v-1", "Paul", "PAUL@example.test", null, true, false, "fr", "/")); // même personne : pas de doublon
        var l = leads.list("toContact", "paul");
        assertThat(l).hasSize(1);
        Long id = l.get(0).id();
        assertThat(leads.whatsappLink(mk, id, "Bonjour {prenom}")).startsWith("https://wa.me/237690000001?text=Bonjour+Paul");

        // Double opt-in : un seul lien de confirmation (le second formulaire, < 10 min, n'en renvoie pas), jeton jamais stocké en clair.
        var bodyCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(sender, org.mockito.Mockito.times(1)).sendEmail(org.mockito.ArgumentMatchers.eq("paul@example.test"),
                org.mockito.ArgumentMatchers.startsWith("Confirmez votre adresse"), bodyCaptor.capture());
        String link = bodyCaptor.getValue().lines().filter(x -> x.contains("/confirm-email?t=")).findFirst().orElseThrow();
        String confirmToken = link.substring(link.indexOf("t=") + 2).trim();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM leads WHERE email_confirm_hash = ?", Long.class, confirmToken)).isZero();
        assertThat(leads.list("toConfirm", "paul")).hasSize(1);
        assertThat(leads.sendEmail(mk, List.of(id), "x", "y").skipped()).as("pas de relance avant confirmation").isEqualTo(1);
        assertThatThrownBy(() -> leads.requestConfirmation(mk, id))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("LEAD_CONFIRM_TOO_SOON");
        assertThat(leads.confirmEmail("faux-jeton")).isFalse();
        assertThat(leads.confirmEmail(confirmToken)).isTrue();
        assertThat(leads.confirmEmail(confirmToken)).as("lien à usage unique").isFalse();
        assertThat(leads.list("toConfirm", "paul")).isEmpty();
        assertThatThrownBy(() -> leads.requestConfirmation(mk, id))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("LEAD_ALREADY_CONFIRMED");

        var r = leads.sendEmail(mk, List.of(id), "KIFAA pour {prenom}", "Bonjour {prenom}, découvrez KIFAA.");
        assertThat(r.sent()).isEqualTo(1);
        org.mockito.Mockito.verify(sender).sendEmail(org.mockito.ArgumentMatchers.eq("paul@example.test"),
                org.mockito.ArgumentMatchers.eq("KIFAA pour Paul"),
                org.mockito.ArgumentMatchers.contains("/unsubscribe?t="));
        String tok = jdbc.queryForObject("SELECT unsubscribe_token FROM leads WHERE id = ?", String.class, id);
        assertThat(leads.unsubscribe(tok)).isTrue();
        assertThat(leads.sendEmail(mk, List.of(id), "x", "y").skipped()).as("plus jamais relancé").isEqualTo(1);
        assertThatThrownBy(() -> leads.whatsappLink(mk, id, "x"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("LEAD_NO_WHATSAPP_CONSENT");
        // Un tiers qui ressaisit ces coordonnées ne lève pas la désinscription.
        leads.capture(new LeadInput("v-2", "Paul", "paul@example.test", null, true, false, "fr", "/"));
        assertThat(leads.list("optedOut", "paul")).hasSize(1);

        // Nouvelle adresse saisie pour ce prospect (même numéro) : la confirmation de l'ancienne ne vaut pas pour la nouvelle.
        leads.capture(new LeadInput("v-3", "Awa", "awa@example.test", "+237 690 00 00 02", true, true, "fr", "/"));
        Long awa = leads.list("all", "awa").get(0).id();
        jdbc.update("UPDATE leads SET email_confirmed_at = UTC_TIMESTAMP(6), opted_out_at = NULL WHERE id = ?", awa);
        leads.capture(new LeadInput("v-3", "Awa", "autre@example.test", "+237 690 00 00 02", true, false, "fr", "/"));
        assertThat(leads.list("toConfirm", "autre")).hasSize(1);
    }

    @Test
    void visitorWithoutAccountWritesToCustomerService() throws Exception {
        String ip = "10.9." + (int) (Math.random() * 200) + ".7";
        // Prénom obligatoire.
        mvc.perform(post("/api/v1/public/support-chat").with(r -> { r.setRemoteAddr(ip); return r; }).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"firstName":" ","message":"Bonjour"}"""))
                .andExpect(status().isBadRequest());
        // Démarrage sans compte : un jeton secret est renvoyé une seule fois.
        String started = mvc.perform(post("/api/v1/public/support-chat").with(r -> { r.setRemoteAddr(ip); return r; })
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"firstName":"Léa","email":"lea@example.test","notifyEmail":true,"language":"fr","message":"Comment fonctionne le paiement sécurisé ?"}"""))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.session.messages[0].mine").value(true))
                .andReturn().getResponse().getContentAsString();
        String token = com.jayway.jsonpath.JsonPath.read(started, "$.token");
        Integer chatId = com.jayway.jsonpath.JsonPath.read(started, "$.session.id");
        assertThat(token).hasSize(64);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM guest_chats WHERE token_hash = ?", Long.class, token)).as("jeton jamais stocké en clair").isZero();

        // Jeton absent ou faux : discussion introuvable.
        mvc.perform(get("/api/v1/public/support-chat")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("GUEST_CHAT_NOT_FOUND"));
        mvc.perform(get("/api/v1/public/support-chat").header("X-Guest-Token", "faux")).andExpect(status().isNotFound());

        // Le service client voit la discussion (non lue) ; un compte sans la permission SUPPORT_CHAT, non.
        User agent = newStaff("CHAT_AGENT");
        String agentToken = token(agent, Set.of(), Set.of());
        User other = newStaff("AUDITOR");
        mvc.perform(get("/api/v1/chat/guests").header("Authorization", token(other, Set.of(), Set.of()))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/chat/unread").header("Authorization", agentToken)).andExpect(jsonPath("$.guests").value(org.hamcrest.Matchers.greaterThanOrEqualTo(1)));
        mvc.perform(get("/api/v1/chat/guests?q=lea@example").header("Authorization", agentToken))
                .andExpect(jsonPath("$[0].id").value(chatId)).andExpect(jsonPath("$[0].kind").value("GUEST"))
                .andExpect(jsonPath("$[0].unread").value(1)).andExpect(jsonPath("$[0].email").value("lea@example.test"));

        // Réponse de l'agent pendant que le visiteur est sur la page : pas d'e-mail.
        mvc.perform(get("/api/v1/chat/guests/" + chatId + "/messages").header("Authorization", agentToken))
                .andExpect(jsonPath("$.messages[0].senderName").value("Léa"));
        mvc.perform(post("/api/v1/chat/guests/" + chatId + "/messages").header("Authorization", agentToken).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"body":"Bonjour Léa, l'argent reste bloqué jusqu'à la livraison."}""")).andExpect(status().isOk());
        org.mockito.Mockito.verify(sender, org.mockito.Mockito.never()).sendEmail(org.mockito.ArgumentMatchers.eq("lea@example.test"),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

        // Le visiteur voit la réponse au nom du service client ; son message est marqué lu (✓✓).
        mvc.perform(get("/api/v1/public/support-chat").header("X-Guest-Token", token))
                .andExpect(jsonPath("$.messages[0].read").value(true))
                .andExpect(jsonPath("$.messages[1].mine").value(false))
                .andExpect(jsonPath("$.messages[1].senderName").value("Service client KIFAA"));
        mvc.perform(post("/api/v1/public/support-chat/messages").header("X-Guest-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"body":"Merci !"}""")).andExpect(status().isOk());

        // Visiteur parti : la réponse suivante lui est envoyée par e-mail (il l'a demandé).
        jdbc.update("UPDATE guest_chats SET guest_last_seen_at = UTC_TIMESTAMP(6) - INTERVAL 10 MINUTE WHERE id = ?", chatId);
        mvc.perform(post("/api/v1/chat/guests/" + chatId + "/messages").header("Authorization", agentToken).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"body":"Avec plaisir, à bientôt."}""")).andExpect(status().isOk());
        org.mockito.Mockito.verify(sender).sendEmail(org.mockito.ArgumentMatchers.eq("lea@example.test"),
                org.mockito.ArgumentMatchers.eq("Le service client KIFAA vous a répondu"), org.mockito.ArgumentMatchers.contains("Avec plaisir"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE action = 'GUEST_CHAT_REPLY' AND actor_user_id = ?",
                Long.class, agent.getId())).isEqualTo(2L);

        // Discussion close : le visiteur ne peut plus y écrire.
        mvc.perform(post("/api/v1/chat/guests/" + chatId + "/close").header("Authorization", agentToken)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/public/support-chat/messages").header("X-Guest-Token", token).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"body":"Encore une question"}""")).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("GUEST_CHAT_CLOSED"));

        // Anti-abus : 5 nouvelles discussions par heure et par adresse.
        for (int i = 0; i < 4; i++) {
            mvc.perform(post("/api/v1/public/support-chat").with(r -> { r.setRemoteAddr(ip); return r; }).contentType(MediaType.APPLICATION_JSON)
                    .content("""
                            {"firstName":"X","message":"test"}""")).andExpect(status().isCreated());
        }
        mvc.perform(post("/api/v1/public/support-chat").with(r -> { r.setRemoteAddr(ip); return r; }).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"firstName":"X","message":"test"}"""))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("GUEST_CHAT_LIMIT"));
    }
}
