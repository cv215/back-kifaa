package com.kifaa.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.service.UserSummaryAssembler;
import com.kifaa.commission.repository.CommissionRuleRepository;
import com.kifaa.payout.PayoutService;
import com.kifaa.shared.error.BusinessException;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Page « Règles » (HTTP) et montant minimal de retrait. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AdminRulesHttpIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired MockMvc mvc;
    @Autowired StaffAdminService staff;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository sessions;
    @Autowired JwtService jwt;
    @Autowired CommissionRuleRepository rules;
    @Autowired PayoutService payouts;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Contrôle d'adresse du webhook par le prestataire : 200 en GET et en POST, même avant l'activation de Notch Pay. */
    @Test
    void webhookAddressCheck() throws Exception {
        mvc.perform(get("/api/v1/payments/webhooks/SANDBOX")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ready"));
        mvc.perform(get("/api/v1/payments/webhooks/NOTCHPAY")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("inactive"));
        mvc.perform(post("/api/v1/payments/webhooks/NOTCHPAY").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ignored"));
        mvc.perform(post("/api/v1/payments/webhooks/NOTCHPAY")).andExpect(status().isOk());
        // Prestataire actif : une notification non signée reste refusée.
        mvc.perform(post("/api/v1/payments/webhooks/SANDBOX").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void commissionRulesPageFlow() throws Exception {
        Long id = staff.createStaff(null, "sa" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (50000000 + (int) (Math.random() * 9_000_000)), "S", "A", Set.of("ADMIN")).id();
        var u = users.findById(id).orElseThrow();
        var s = sessions.save(new UserSession(id, "h" + UUID.randomUUID(), "dev", "127.0.0.1", "it", Instant.now(),
                Instant.now().plusSeconds(3600)));
        String token = "Bearer " + jwt.issueAccessToken(id, u.getUserCode(), s.getId(),
                UserSummaryAssembler.permissionCodes(u), UserSummaryAssembler.roleCodes(u), false);
        mvc.perform(get("/api/v1/admin/commission-rules").header("Authorization", token)).andExpect(status().isOk());

        // Une règle sans partage ne peut pas être activée : refus explicite (422), jamais une erreur 500.
        var noSplit = rules.findAll().stream().filter(r -> r.getPayerSharePct() == null
                && !r.getCategory().startsWith("TRANSFER_")).findFirst().orElseThrow();
        mvc.perform(post("/api/v1/admin/config-changes").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"changeType\":\"ACTIVATE_COMMISSION_RULE\",\"targetId\":" + noSplit.getId() + "}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("COMMISSION_SPLIT_NOT_DEFINED"));

        // Nouvelle version avec partage : brouillon créé, puis demande d'activation acceptée.
        String created = mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + noSplit.getCategory() + "\",\"labelFr\":\"a\",\"labelEn\":\"b\","
                                + "\"ratePercent\":3,\"payerSharePct\":50,\"payeeSharePct\":50,\"roundingMode\":\"\",\"note\":\"\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String newId = created.replaceAll("^\\{\"id\":(\\d+).*$", "$1");
        mvc.perform(post("/api/v1/admin/config-changes").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"changeType\":\"ACTIVATE_COMMISSION_RULE\",\"targetId\":" + newId + "}"))
                .andExpect(status().isCreated());

        // Un administrateur ordinaire ne peut pas activer directement (double approbation obligatoire).
        mvc.perform(post("/api/v1/admin/commission-rules/" + newId + "/activate").header("Authorization", token))
                .andExpect(status().isForbidden());

        // Super administrateur : activation immédiate, désactivation, réactivation ; la demande en attente est close.
        var roles = new java.util.HashSet<>(UserSummaryAssembler.roleCodes(u));
        roles.add("SUPER_ADMIN");
        String su = "Bearer " + jwt.issueAccessToken(id, u.getUserCode(), s.getId(), UserSummaryAssembler.permissionCodes(u), roles, false);
        mvc.perform(post("/api/v1/admin/commission-rules/" + newId + "/activate").header("Authorization", su)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(newId)).orElseThrow().getStatus()).isEqualTo("ACTIVE");
        org.assertj.core.api.Assertions.assertThat(rules.findAll().stream()
                .filter(r -> r.getCategory().equals(noSplit.getCategory()) && "ACTIVE".equals(r.getStatus())).count()).isEqualTo(1);
        mvc.perform(get("/api/v1/admin/config-changes").header("Authorization", su))
                .andExpect(jsonPath("$[?(@.targetId == " + newId + ")].status").value("REJECTED"));
        mvc.perform(post("/api/v1/admin/commission-rules/" + newId + "/activate").header("Authorization", su))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RULE_ALREADY_ACTIVE"));
        mvc.perform(post("/api/v1/admin/commission-rules/" + newId + "/deactivate").header("Authorization", su)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(newId)).orElseThrow().getStatus()).isEqualTo("RETIRED");
        mvc.perform(post("/api/v1/admin/commission-rules/" + newId + "/activate").header("Authorization", su)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(newId)).orElseThrow().getStatus()).isEqualTo("ACTIVE");

        // « Enregistrer et activer » : réservé au super administrateur.
        String body = "{\"category\":\"" + noSplit.getCategory() + "\",\"labelFr\":\"a\",\"labelEn\":\"b\","
                + "\"ratePercent\":2.5,\"payerSharePct\":60,\"payeeSharePct\":40,\"activateNow\":true}";
        mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", token).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("SUPER_ADMIN_REQUIRED"));
        mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", su).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("ACTIVE"));
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(newId)).orElseThrow().getStatus()).isEqualTo("RETIRED");

        // Côté utilisateurs, immédiatement : une seule ligne pour la catégorie, la nouvelle règle active, et le simulateur l'applique.
        String cat = noSplit.getCategory();
        mvc.perform(get("/api/v1/public/commission-rules"))
                .andExpect(jsonPath("$[?(@.category == '" + cat + "')]", org.hamcrest.Matchers.hasSize(1)))
                .andExpect(jsonPath("$[?(@.category == '" + cat + "')].ratePercent").value(2.5))
                .andExpect(jsonPath("$[?(@.category == '" + cat + "')].status").value("ACTIVE"));
        mvc.perform(post("/api/v1/public/fees/simulate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + cat + "\",\"amount\":100000}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.commissionTotal").value(2500));

        // Version en attente bloquée : la règle en vigueur ne change pas ; elle peut être réactivée ensuite.
        String pendingV = mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + cat + "\",\"labelFr\":\"a\",\"labelEn\":\"b\",\"ratePercent\":9,\"payerSharePct\":50,\"payeeSharePct\":50}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*$", "$1");
        mvc.perform(post("/api/v1/admin/commission-rules/" + pendingV + "/deactivate").header("Authorization", su)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(pendingV)).orElseThrow().getStatus()).isEqualTo("RETIRED");
        mvc.perform(get("/api/v1/public/commission-rules"))
                .andExpect(jsonPath("$[?(@.category == '" + cat + "')].ratePercent").value(2.5));

        // Catégorie désactivée : le simulateur refuse explicitement (aucun taux appliqué en silence).
        Long activeId = rules.findAll().stream().filter(r -> r.getCategory().equals(cat) && "ACTIVE".equals(r.getStatus()))
                .findFirst().orElseThrow().getId();
        mvc.perform(post("/api/v1/admin/commission-rules/" + activeId + "/deactivate").header("Authorization", su)).andExpect(status().isOk());
        mvc.perform(post("/api/v1/public/fees/simulate").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + cat + "\",\"amount\":100000}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("COMMISSION_RULE_NOT_VALIDATED"));
        mvc.perform(post("/api/v1/admin/commission-rules/" + activeId + "/activate").header("Authorization", su)).andExpect(status().isOk());

        // Suppression (super administrateur uniquement) : version jamais appliquée supprimée, demande en attente close.
        String draft = mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"category\":\"" + cat + "\",\"labelFr\":\"a\",\"labelEn\":\"b\",\"ratePercent\":7,\"payerSharePct\":50,\"payeeSharePct\":50}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString().replaceAll("^\\{\"id\":(\\d+).*$", "$1");
        mvc.perform(post("/api/v1/admin/config-changes").header("Authorization", token).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"changeType\":\"ACTIVATE_COMMISSION_RULE\",\"targetId\":" + draft + "}"))
                .andExpect(status().isCreated());
        mvc.perform(delete("/api/v1/admin/commission-rules/" + draft).header("Authorization", token)).andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/admin/commission-rules/" + draft).header("Authorization", su)).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThat(rules.findById(Long.valueOf(draft))).isEmpty();
        mvc.perform(get("/api/v1/admin/config-changes").header("Authorization", su))
                .andExpect(jsonPath("$[?(@.targetId == " + draft + ")].status").value("REJECTED"));
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE action = 'CONFIG_RULE_DELETED' AND entity_id = ?", Long.class, draft)).isEqualTo(1L);
        // Règle active : à désactiver d'abord. Règle déjà appliquée : conservée (preuve comptable).
        mvc.perform(delete("/api/v1/admin/commission-rules/" + activeId).header("Authorization", su))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RULE_DELETE_ACTIVE"));
        jdbc.update("INSERT INTO commission_calculations (rule_id, category, rule_version, base_amount, rate_percent, total, payer_part, payee_part, "
                + "subject_type, subject_ref, created_at) VALUES (?, ?, 1, 1000, 5, 50, 25, 25, 'TEST', 'IT', UTC_TIMESTAMP(6))", Long.valueOf(pendingV), cat);
        mvc.perform(delete("/api/v1/admin/commission-rules/" + pendingV).header("Authorization", su))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RULE_IN_USE"));
        mvc.perform(delete("/api/v1/admin/commission-rules/999999").header("Authorization", su)).andExpect(status().isNotFound());

        // Anciennes règles de frais : remplacées par le moteur financier (historique en lecture seule).
        mvc.perform(post("/api/v1/admin/fee-rules").header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FEE_RULES_REPLACED"));
        mvc.perform(post("/api/v1/admin/fee-rules/1/activate").header("Authorization", su))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FEE_RULES_REPLACED"));
        mvc.perform(get("/api/v1/admin/fee-rules").header("Authorization", su)).andExpect(status().isOk());

        // JSON illisible : 400 MALFORMED_REQUEST au lieu d'une « erreur inattendue ».
        mvc.perform(post("/api/v1/admin/commission-rules").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ratePercent\":\"abc\""))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void payoutBelowMinimumIsRefused() throws Exception {
        assertThatThrownBy(() -> payouts.quote(1L, 1L, PayoutService.MIN_AMOUNT - 1))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("PAYOUT_BELOW_MINIMUM");
        assertThatThrownBy(() -> payouts.request(1L, "k-" + UUID.randomUUID(), 1L, 500))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("PAYOUT_BELOW_MINIMUM");
    }

}
