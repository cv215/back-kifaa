package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kifaa.finance.service.FinancialEngine;
import com.kifaa.finance.service.FinancialRuleService;
import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.domain.UserSession;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.repository.UserSessionRepository;
import com.kifaa.identityaccess.security.JwtService;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.service.UserSummaryAssembler;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.ledger.domain.AccountKind;
import com.kifaa.ledger.service.LedgerService;
import com.kifaa.payment.provider.PaymentProviderAdapter.Outcome;
import com.kifaa.payment.service.PaymentService;
import com.kifaa.payout.Payout;
import com.kifaa.payout.PayoutDestination;
import com.kifaa.payout.PayoutDestinationRepository;
import com.kifaa.payout.PayoutService;
import com.kifaa.shared.crypto.DataEncryptionService;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transfer.TransferService;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Moteur financier sur une vraie base MySQL : approbation des règles par le Super Admin, dépôt, retraits (scénarios A, B,
 * C et retenue de 1 %), transferts à 5 %, 4 % et 3,5 %, CP = 1,5 %, SA, refus, idempotence, journal immuable.
 * Commission SasPay simulée : 1,75 % (environnement de simulation uniquement).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FinancialEngineIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("kifaa.payments.sandbox-fee-percent", () -> "1.75");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthService auth;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository sessions;
    @Autowired JwtService jwt;
    @Autowired StaffAdminService staff;
    @Autowired FinancialRuleService rules;
    @Autowired FinancialEngine engine;
    @Autowired PaymentService payments;
    @Autowired PayoutService payouts;
    @Autowired PayoutDestinationRepository destinations;
    @Autowired DataEncryptionService crypto;
    @Autowired TransferService transfers;
    @Autowired LedgerService ledger;

    // ------------------------------------------------------------------ outils

    private Long newUser(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var t = auth.register(new RegisterRequest(User.AccountType.INDIVIDUAL, "Test", tag,
                "+2376" + (10000000 + Math.abs(suffix.hashCode() % 89999999)), "CM", "Douala", tag + suffix + "@example.test",
                "Password123", "fr", null, null, "dev-" + suffix, null, true), "127.0.0.1", "it");
        User u = users.findById(t.user().id()).orElseThrow();
        u.setEmailVerified(true);
        u.setPhoneVerified(true);
        users.save(u);
        return u.getId();
    }

    private String[] staffTokens() {
        Long id = staff.createStaff(null, "fe" + UUID.randomUUID().toString().substring(0, 6) + "@kifaa.test",
                "+2376" + (60000000 + (int) (Math.random() * 9_000_000)), "F", "E", Set.of("ADMIN")).id();
        var u = users.findById(id).orElseThrow();
        var s = sessions.save(new UserSession(id, "h" + UUID.randomUUID(), "dev", "127.0.0.1", "it", Instant.now(),
                Instant.now().plusSeconds(3600)));
        String admin = "Bearer " + jwt.issueAccessToken(id, u.getUserCode(), s.getId(),
                UserSummaryAssembler.permissionCodes(u), UserSummaryAssembler.roleCodes(u), false);
        var roles = new HashSet<>(UserSummaryAssembler.roleCodes(u));
        roles.add("SUPER_ADMIN");
        String su = "Bearer " + jwt.issueAccessToken(id, u.getUserCode(), s.getId(), UserSummaryAssembler.permissionCodes(u), roles, false);
        return new String[]{admin, su};
    }

    private JsonNode call(org.springframework.test.web.servlet.RequestBuilder rb, int expected) throws Exception {
        String body = mvc.perform(rb).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return body.isEmpty() ? null : json.readTree(body);
    }

    private static String params(String client, String supplier, String businessMode, String business) {
        return "{\"transferRateClient\":" + client + ",\"transferRateSupplier\":" + supplier + ",\"businessTransferMode\":\""
                + businessMode + "\",\"transferRateBusiness\":" + business + ",\"transferConditionConfirmed\":true,"
                + "\"roundingMode\":\"HALF_UP\",\"notes\":\"IT\"}";
    }

    private void deposit(Long user, long amount) {
        var init = payments.deposit(user, "dep-" + UUID.randomUUID(), amount, "SANDBOX", null);
        payments.simulate(user, init.payment().getReference(), Outcome.SUCCEEDED);
        payments.simulate(user, init.payment().getReference(), Outcome.SUCCEEDED); // rejouée : aucun second crédit
    }

    private Long sandboxDestination(Long user) {
        PayoutDestination d = new PayoutDestination(user, "SANDBOX", "Titulaire", crypto.encrypt("+237690000001"), "•••0001", Instant.now());
        d.markVerified(Instant.now());
        return destinations.save(d).getId();
    }

    private long sd(Long user) {
        return engine.balances(user).sd();
    }

    private long sp(Long user) {
        return engine.balances(user).sp();
    }

    private long account(String code) {
        return ledger.balanceOf(code);
    }

    private long count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    // ------------------------------------------------------------------ approbation des règles

    @Test
    @Order(1)
    void rulesRequireSuperAdminApprovalAndActivationWithFullHistory() throws Exception {
        Long v1 = count("SELECT id FROM financial_rule_versions WHERE version = 1");
        assertThat(jdbc.queryForObject("SELECT status FROM financial_rule_versions WHERE id = ?", String.class, v1))
                .as("version 1 intégrée en attente, jamais active d'office").isEqualTo("PENDING_APPROVAL");
        Long client = newUser("norules");
        assertThatThrownBy(() -> payments.deposit(client, "dep-" + UUID.randomUUID(), 10_000, "SANDBOX", null))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("FINANCIAL_RULES_NOT_ACTIVE");

        String[] t = staffTokens();
        String admin = t[0];
        String su = t[1];
        // Un administrateur ordinaire ne peut ni modifier, ni approuver, ni activer, ni lire SA ou SP.
        call(put("/api/v1/admin/finance/rules/" + v1).header("Authorization", admin).contentType(MediaType.APPLICATION_JSON)
                .content(params("5", "4", "RATE", "3.5")), 403);
        call(post("/api/v1/admin/finance/rules/" + v1 + "/approve").header("Authorization", admin), 403);
        call(post("/api/v1/admin/finance/rules/" + v1 + "/activate").header("Authorization", admin), 403);
        call(get("/api/v1/admin/finance/administrative-balance").header("Authorization", admin), 403);
        call(get("/api/v1/admin/finance/users/" + client + "/balances").header("Authorization", admin), 403);

        // Une règle non approuvée ne peut pas être activée ; une règle incomplète ne peut pas être approuvée.
        mvc.perform(post("/api/v1/admin/finance/rules/" + v1 + "/activate").header("Authorization", su))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FINANCIAL_RULE_BAD_STATUS"));
        mvc.perform(post("/api/v1/admin/finance/rules/" + v1 + "/approve").header("Authorization", su))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FINANCIAL_RULE_INCOMPLETE"));
        // Aucun taux arbitraire : p ∈ {5 ; 4 ; 3,5}.
        mvc.perform(put("/api/v1/admin/finance/rules/" + v1).header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                        .content(params("6", "4", "DISABLED", "null")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TRANSFER_RATE_NOT_ALLOWED"));

        // Le Super Admin complète, approuve puis active la version 1.
        call(put("/api/v1/admin/finance/rules/" + v1).header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                .content(params("4", "4", "DISABLED", "null")), 200);
        assertThat(call(post("/api/v1/admin/finance/rules/" + v1 + "/approve").header("Authorization", su), 200)
                .get("status").asText()).isEqualTo("APPROVED");
        mvc.perform(put("/api/v1/admin/finance/rules/" + v1).header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                        .content(params("5", "4", "DISABLED", "null")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("FINANCIAL_RULE_NOT_EDITABLE"));
        assertThat(call(post("/api/v1/admin/finance/rules/" + v1 + "/activate").header("Authorization", su), 200)
                .get("status").asText()).isEqualTo("ACTIVE");
        assertThat(rules.requireActive().getId()).isEqualTo(v1);

        // Version 2 refusée : elle reste inactive, la version 1 reste la référence.
        Long v2 = call(post("/api/v1/admin/finance/rules").header("Authorization", su), 201).get("id").asLong();
        call(put("/api/v1/admin/finance/rules/" + v2).header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                .content(params("3.5", "4", "DISABLED", "null")), 200);
        call(post("/api/v1/admin/finance/rules/" + v2 + "/submit").header("Authorization", su), 200);
        call(post("/api/v1/admin/finance/rules/" + v2 + "/reject").header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"\"}"), 400);
        assertThat(call(post("/api/v1/admin/finance/rules/" + v2 + "/reject").header("Authorization", su)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Taux non validé\"}"), 200).get("status").asText())
                .isEqualTo("REJECTED");
        mvc.perform(post("/api/v1/admin/finance/rules/" + v2 + "/activate").header("Authorization", su))
                .andExpect(status().isConflict());
        assertThat(rules.requireActive().getId()).isEqualTo(v1);

        // Version 3 : remplace la version 1 (SUPERSEDED), avec les trois taux et la configuration Entreprise validée.
        Long v3 = call(post("/api/v1/admin/finance/rules").header("Authorization", su), 201).get("id").asLong();
        call(put("/api/v1/admin/finance/rules/" + v3).header("Authorization", su).contentType(MediaType.APPLICATION_JSON)
                .content(params("5", "4", "RATE", "3.5")), 200);
        call(post("/api/v1/admin/finance/rules/" + v3 + "/submit").header("Authorization", su), 200);
        call(post("/api/v1/admin/finance/rules/" + v3 + "/approve").header("Authorization", su), 200);
        call(post("/api/v1/admin/finance/rules/" + v3 + "/activate").header("Authorization", su), 200);
        assertThat(rules.requireActive().getId()).isEqualTo(v3);
        assertThat(jdbc.queryForObject("SELECT status FROM financial_rule_versions WHERE id = ?", String.class, v1)).isEqualTo("SUPERSEDED");
        assertThat(count("SELECT COUNT(*) FROM financial_rule_versions WHERE status = 'ACTIVE'")).isEqualTo(1L);

        // Historique conservé : approbateur, dates, paramètres modifiés, activation, remplacement, refus.
        JsonNode history = call(get("/api/v1/admin/finance/rules/history").header("Authorization", su), 200);
        List<String> actions = new java.util.ArrayList<>();
        history.forEach(e -> actions.add(e.get("versionId").asLong() + ":" + e.get("action").asText()));
        assertThat(actions).contains(v1 + ":SEEDED", v1 + ":PARAMETERS_CHANGED", v1 + ":APPROVED", v1 + ":ACTIVATED",
                v1 + ":SUPERSEDED", v2 + ":REJECTED", v3 + ":ACTIVATED");
        JsonNode v1View = null;
        for (JsonNode v : call(get("/api/v1/admin/finance/rules").header("Authorization", su), 200)) {
            if (v.get("id").asLong() == v1) {
                v1View = v;
            }
        }
        assertThat(v1View.get("approvedBy").isNull()).isFalse();
        assertThat(v1View.get("activatedAt").isNull()).isFalse();
        assertThat(v1View.get("supersededAt").isNull()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM financial_rule_events WHERE version_id = ? AND action = 'PARAMETERS_CHANGED' "
                + "AND details LIKE '%p client%'", v1)).isPositive();
        assertThatThrownBy(() -> jdbc.update("DELETE FROM financial_rule_events WHERE version_id = ?", v1))
                .as("historique non modifiable").isInstanceOf(Exception.class);
        call(get("/api/v1/admin/finance/administrative-balance").header("Authorization", su), 200);

        // Page Tarifs : règles actives publiques, sans donnée interne (ni SP, ni SA, ni CP).
        JsonNode pub = call(get("/api/v1/public/financial-rules"), 200);
        assertThat(pub.get("active").asBoolean()).isTrue();
        assertThat(pub.get("transferRateClient").decimalValue()).isEqualByComparingTo("5");
        assertThat(pub.get("transferRateBusiness").decimalValue()).isEqualByComparingTo("3.5");
        assertThat(pub.has("transferCommissionPercent")).isFalse();
        // Consultation de SP : permission dédiée, absente d'un simple jeton administrateur.
        call(get("/api/v1/admin/finance/users/" + client + "/balances").header("Authorization", su), 403);
    }

    // ------------------------------------------------------------------ dépôt

    @Test
    @Order(2)
    void depositCreditsSdAndSpAfterProviderFeeWithoutCommission() {
        Long u = newUser("depo");
        long sa = engine.administrativeBalance();
        long fees = account("PLATFORM_PROVIDER_FEES:SANDBOX");
        deposit(u, 100_000);
        assertThat(sd(u)).as("SD = montant du dépôt").isEqualTo(100_000);
        assertThat(sp(u)).as("SP = montant après commission SasPay (1,75 %)").isEqualTo(98_250);
        assertThat(engine.administrativeBalance()).as("CP = 0, SA inchangé").isEqualTo(sa);
        assertThat(account("PLATFORM_PROVIDER_FEES:SANDBOX") - fees).isEqualTo(1_750);
        Map<String, Object> op = jdbc.queryForMap("SELECT * FROM financial_operations WHERE operation_type = 'DEPOSIT' AND user_id = ?", u);
        assertThat(((Number) op.get("provider_fee")).longValue()).isEqualTo(1_750);
        assertThat(((Number) op.get("sp_after")).longValue()).isEqualTo(98_250);
        assertThat(count("SELECT COUNT(*) FROM financial_operations WHERE operation_type = 'DEPOSIT' AND user_id = ?", u))
                .as("aucun double crédit").isEqualTo(1L);
        assertThatThrownBy(() -> jdbc.update("UPDATE financial_operations SET initial_amount = 1 WHERE user_id = ?", u))
                .as("journal financier immuable").isInstanceOf(Exception.class);
        assertThat(ledger.globalImbalance()).isZero();
    }

    // ------------------------------------------------------------------ retraits

    @Test
    @Order(3)
    void withdrawalTakesTwoPercentForClientsThenTheProviderFee() {
        Long u = newUser("withd");
        deposit(newUser("liquidity"), 500_000); // liquidité chez le prestataire simulé
        deposit(u, 100_000);
        assertThat(sd(u)).as("dépôt : le montant confirmé est crédité tel quel").isEqualTo(100_000);
        Long dest = sandboxDestination(u);
        long sa = engine.administrativeBalance();

        // minimum 3 000 FCFA
        assertThatThrownBy(() -> payouts.quote(u, dest, 2_999))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("PAYOUT_BELOW_MINIMUM"));
        // plus que le solde : refus, rien ne change
        assertThatThrownBy(() -> payouts.request(u, "po-" + UUID.randomUUID(), dest, 100_100))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("WITHDRAWAL_IMPOSSIBLE"));
        assertThat(sd(u)).isEqualTo(100_000);
        assertThat(payouts.quote(u, dest, 100_100).allowed()).isFalse();
        assertThat(payouts.quote(u, dest, 100_100).refusalReason()).isEqualTo("INSUFFICIENT_BALANCE");

        // aperçu d'un retrait de 3 000 : 2 % KIFAA = 60 ; SasPay reçoit 2 940 et prélève 1,75 % = 51 ; reçu 2 889
        var q3 = payouts.quote(u, dest, 3_000);
        assertThat(q3.commissionRate()).isEqualByComparingTo("2");
        assertThat(q3.commission()).isEqualTo(60);
        assertThat(q3.providerFee()).isEqualTo(51);
        assertThat(q3.realAmount()).isEqualTo(2_889).isLessThan(3_000);
        assertThat(q3.debited()).isEqualTo(3_000);
        assertThat(q3.balanceAfter()).isEqualTo(97_000);
        assertThat(q3.minAmount()).isEqualTo(3_000);
        assertThat(q3.maxAmount()).isEqualTo(100_000);

        // retrait de 50 000 : commission 1 000 ; envoyé 49 000 ; commission SasPay 858 ; reçu 48 142
        String key = "po-" + UUID.randomUUID();
        Payout b = payouts.request(u, key, dest, 50_000);
        assertThat(payouts.request(u, key, dest, 50_000).getReference()).as("idempotent").isEqualTo(b.getReference());
        assertThat(sd(u)).as("seul le montant saisi est débité").isEqualTo(50_000);
        assertThat(engine.administrativeBalance() - sa).as("commission KIFAA").isEqualTo(1_000);
        assertThat(b.getRealAmount()).isEqualTo(48_142);
        assertThat(b.sentToProvider()).isEqualTo(49_000);
        assertThat(b.getFee()).isEqualTo(858);
        payments.simulate(u, b.getReference(), Outcome.SUCCEEDED);
        assertThat(count("SELECT COUNT(*) FROM financial_operations WHERE reference = ? AND status = 'SETTLED'", b.getReference())).isEqualTo(1L);
        assertThat(count("SELECT COUNT(*) FROM payouts WHERE reference = ? AND status = 'CONFIRMED'", b.getReference())).isEqualTo(1L);

        // tout le solde restant peut être retiré ; en cas d'échec tout est rétabli (solde et commission)
        Payout c = payouts.request(u, "po-" + UUID.randomUUID(), dest, 50_000);
        assertThat(sd(u)).isZero();
        assertThat(engine.administrativeBalance() - sa).isEqualTo(2_000);
        payments.simulate(u, c.getReference(), Outcome.FAILED);
        assertThat(sd(u)).isEqualTo(50_000);
        assertThat(engine.administrativeBalance() - sa).isEqualTo(1_000);
        assertThat(ledger.globalImbalance()).isZero();
    }

    @Test
    @Order(4)
    void businessWithdrawalTakesOnePercent() {
        Long u = newUser("biz");
        jdbc.update("UPDATE users SET account_type = 'BUSINESS' WHERE id = ?", u);
        deposit(u, 20_000);
        Long dest = sandboxDestination(u);
        long sa = engine.administrativeBalance();
        // 1 % de 10 000 = 100 ; envoyé 9 900 ; commission SasPay 173 ; reçu 9 727
        Payout p = payouts.request(u, "po-" + UUID.randomUUID(), dest, 10_000);
        assertThat(sd(u)).isEqualTo(10_000);
        assertThat(engine.administrativeBalance() - sa).isEqualTo(100);
        assertThat(p.getRealAmount()).isEqualTo(9_727);
        Map<String, Object> op = jdbc.queryForMap("SELECT * FROM financial_operations WHERE operation_type = 'WITHDRAWAL' AND user_id = ?", u);
        assertThat(((Number) op.get("kifaa_commission")).longValue()).isEqualTo(100);
        assertThat(((Number) op.get("provider_fee")).longValue()).isEqualTo(173);
        assertThat(((Number) op.get("real_amount")).longValue()).isEqualTo(9_727);
        assertThat(((Number) op.get("debited_amount")).longValue()).isEqualTo(10_000);
        assertThat(ledger.globalImbalance()).isZero();
    }

    // ------------------------------------------------------------------ transferts

    @Test
    @Order(5)
    void transfersAtFiveFourAndThreePointFivePercent() {
        Long client = newUser("tc");
        Long supplier = newUser("ts");
        Long business = newUser("tb");
        Long r = newUser("tr");
        jdbc.update("UPDATE users SET active_mode = 'SUPPLIER' WHERE id = ?", supplier);
        jdbc.update("UPDATE users SET account_type = 'BUSINESS' WHERE id = ?", business);
        deposit(client, 300_000);
        deposit(supplier, 50_000);
        deposit(business, 50_000);
        String rc = users.findById(r).orElseThrow().getUserCode();
        long sa = engine.administrativeBalance();
        long rest = account("PLATFORM_TRANSFER_FEES:SANDBOX");

        // Client 5 % : MT 100 000 → débit 105 000 ; destinataire +100 000 ; CP 1 500.
        var preview = transfers.preview(client, rc, 100_000);
        assertThat(preview.senderTotal()).isEqualTo(105_000);
        assertThat(preview.ratePercent()).isEqualTo("5");
        String key = "tr-" + UUID.randomUUID();
        var t1 = transfers.execute(client, key, rc, 100_000);
        assertThat(transfers.execute(client, key, rc, 100_000).getReference()).as("aucune double exécution").isEqualTo(t1.getReference());
        assertThat(sd(client)).isEqualTo(195_000);
        assertThat(sp(client)).isEqualTo(294_750 - 105_000);
        assertThat(sd(r)).isEqualTo(100_000);
        assertThat(sp(r)).isEqualTo(100_000);
        assertThat(engine.administrativeBalance() - sa).isEqualTo(1_500);

        // Fournisseur 4 % : MT 10 000 → débit 10 400 ; CP 150.
        transfers.execute(supplier, "tr-" + UUID.randomUUID(), rc, 10_000);
        assertThat(sd(supplier)).isEqualTo(39_600);
        assertThat(sp(supplier)).isEqualTo(49_125 - 10_400);
        // Entreprise 3,5 % : MT 10 000 → débit 10 350 ; CP 150.
        transfers.execute(business, "tr-" + UUID.randomUUID(), rc, 10_000);
        assertThat(sd(business)).isEqualTo(39_650);
        assertThat(sd(r)).isEqualTo(120_000);
        assertThat(engine.administrativeBalance() - sa).as("SA = SA + CP (1,5 % × MT)").isEqualTo(1_800);
        assertThat(account("PLATFORM_TRANSFER_FEES:SANDBOX") - rest).as("p × MT - CP, affectation à valider")
                .isEqualTo(3_500 + 250 + 200);
        assertThat(jdbc.queryForObject("SELECT transfer_rate FROM financial_operations WHERE operation_type = 'TRANSFER' "
                + "AND user_id = ?", java.math.BigDecimal.class, business)).isEqualByComparingTo("3.5");

        // Solde insuffisant : SPf - (MT + p × MT) ≤ 0 → refus, aucun mouvement.
        long before = sd(supplier);
        assertThatThrownBy(() -> transfers.execute(supplier, "tr-" + UUID.randomUUID(), rc, 40_000))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("TRANSFER_INSUFFICIENT_BALANCE"));
        assertThat(sd(supplier)).isEqualTo(before);
        var refused = transfers.preview(supplier, rc, 40_000);
        assertThat(refused.allowed()).isFalse();
        assertThat(refused.refusalReason()).as("motif générique : la condition sur SP n'est pas révélée").isEqualTo("INSUFFICIENT_BALANCE");
        // Montant possible annoncé : accepté tel quel, un franc de plus est refusé ; le refus l'indique aussi.
        long maxT = refused.maxAmount();
        assertThat(maxT).isPositive();
        assertThat(transfers.preview(supplier, rc, maxT).allowed()).isTrue();
        assertThat(transfers.preview(supplier, rc, maxT + 1).allowed()).isFalse();
        assertThatThrownBy(() -> transfers.execute(supplier, "tr-" + UUID.randomUUID(), rc, 40_000))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getDetails()).containsEntry("max", String.valueOf(maxT)));
        // Idempotence : même clé, autre montant → refus explicite, aucune opération.
        assertThatThrownBy(() -> transfers.execute(client, key, rc, 99_999))
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThat(sd(client)).isEqualTo(195_000);

        // Retrait : montant maximal annoncé = plus grand montant accepté par le moteur.
        Long dest = sandboxDestination(supplier);
        var q = payouts.quote(supplier, dest, 1_000_000);
        assertThat(q.allowed()).isFalse();
        assertThat(q.maxAmount()).isGreaterThanOrEqualTo(PayoutService.MIN_AMOUNT);
        assertThat(payouts.quote(supplier, dest, q.maxAmount()).allowed()).isTrue();
        assertThat(payouts.quote(supplier, dest, q.maxAmount() + 1).allowed()).isFalse();
        assertThat(ledger.globalImbalance()).isZero();
        assertThat(ledger.userBalance(client, AccountKind.USER_AVAILABLE)).isEqualTo(sd(client));
    }
    // ------------------------------------------------------------------ double envoi et trésorerie

    @Test
    @Order(6)
    void repeatedDepositIsCreatedOnceAndTreasuryFollowsTheLedger() {
        Long u = newUser("dup");
        Instant day = Instant.now().minusSeconds(3600);
        Map<String, Object> before = engine.platformOverview(day, day);

        // connexion coupée / page rechargée : la même demande revient avec une autre clé
        var first = payments.deposit(u, "dep-" + UUID.randomUUID(), 5_000, "SANDBOX", null);
        var second = payments.deposit(u, "dep-" + UUID.randomUUID(), 5_000, "SANDBOX", null);
        assertThat(second.payment().getReference()).isEqualTo(first.payment().getReference());
        assertThat(count("SELECT COUNT(*) FROM payments WHERE user_id = ?", u)).as("un seul dépôt créé").isEqualTo(1L);

        payments.simulate(u, first.payment().getReference(), Outcome.SUCCEEDED);
        payments.simulate(u, first.payment().getReference(), Outcome.SUCCEEDED); // notification rejouée
        assertThat(sd(u)).as("crédité une seule fois").isEqualTo(5_000);

        Map<String, Object> after = engine.platformOverview(day, day);
        assertThat(n(after, "usersTotal") - n(before, "usersTotal")).isEqualTo(5_000);
        assertThat(n(after, "usersAvailable") - n(before, "usersAvailable")).isEqualTo(5_000);
        @SuppressWarnings("unchecked") Map<String, Long> depA = (Map<String, Long>) after.get("depositsToday");
        @SuppressWarnings("unchecked") Map<String, Long> depB = (Map<String, Long>) before.get("depositsToday");
        assertThat(depA.get("count") - depB.get("count")).isEqualTo(1L);
        assertThat(depA.get("amount") - depB.get("amount")).isEqualTo(5_000L);
        assertThat(n(after, "providerHeld") - n(before, "providerHeld")).as("net reçu chez le prestataire").isBetween(4_800L, 5_000L);
        assertThat(n(after, "ledgerImbalance")).isZero();

        // une fois le premier confirmé, un nouveau dépôt du même montant est bien un nouveau dépôt
        var third = payments.deposit(u, "dep-" + UUID.randomUUID(), 5_000, "SANDBOX", null);
        assertThat(third.payment().getReference()).isNotEqualTo(first.payment().getReference());
    }

    @Test
    @Order(7)
    void superAdminCreditsAndDebitsAnAccountOnceThroughTheLedger() throws Exception {
        Long u = newUser("adj");
        String code = users.findById(u).orElseThrow().getUserCode();
        String[] t = staffTokens();
        String admin = t[0];
        String su = t[1];
        Instant day = Instant.now().minusSeconds(3600);
        Map<String, Object> before = engine.platformOverview(day, day);
        String credit = "{\"direction\":\"CREDIT\",\"amount\":1000,\"reason\":\"Geste commercial\"}";

        // recherche du compte par son nom
        JsonNode found = call(get("/api/v1/admin/users").param("q", "test adj").header("Authorization", su), 200);
        boolean listed = false;
        for (JsonNode n : found.get("content")) { listed |= n.get("userCode").asText().equals(code); }
        assertThat(listed).as("compte trouvé par son nom").isTrue();

        // un administrateur (non Super Admin) ne peut ni créditer ni voir
        call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", admin).header("Idempotency-Key", "k-adm")
                .contentType(MediaType.APPLICATION_JSON).content(credit), 403);
        call(get("/api/v1/admin/finance/adjustments").header("Authorization", admin), 403);
        // l'utilisateur lui-même non plus
        assertThat(sd(u)).isZero();

        // crédit de 1 000 FCFA, envoyé deux fois (double clic / connexion coupée) : un seul mouvement
        JsonNode c1 = call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON).content(credit), 200);
        JsonNode c2 = call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-1")
                .contentType(MediaType.APPLICATION_JSON).content(credit), 200);
        assertThat(c1.get("availableAfter").asLong()).isEqualTo(1_000);
        assertThat(c2.get("alreadyDone").asBoolean()).isTrue();
        assertThat(c2.get("reference").asText()).isEqualTo(c1.get("reference").asText());
        assertThat(sd(u)).as("crédité une seule fois").isEqualTo(1_000);
        assertThat(call(get("/api/v1/admin/finance/users/" + u + "/wallet").header("Authorization", su), 200).get("available").asLong())
                .isEqualTo(1_000);

        // débit de 400 FCFA
        JsonNode d = call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-2")
                .contentType(MediaType.APPLICATION_JSON).content("{\"direction\":\"DEBIT\",\"amount\":400,\"reason\":\"Correction\"}"), 200);
        assertThat(d.get("availableAfter").asLong()).isEqualTo(600);
        assertThat(sd(u)).isEqualTo(600);

        // débit supérieur au solde : refusé, rien ne bouge
        call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-3")
                .contentType(MediaType.APPLICATION_JSON).content("{\"direction\":\"DEBIT\",\"amount\":601,\"reason\":\"Trop\"}"), 422);
        // motif obligatoire, montant positif
        call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-4")
                .contentType(MediaType.APPLICATION_JSON).content("{\"direction\":\"CREDIT\",\"amount\":100,\"reason\":\"\"}"), 400);
        call(post("/api/v1/admin/finance/users/" + u + "/adjust").header("Authorization", su).header("Idempotency-Key", "k-5")
                .contentType(MediaType.APPLICATION_JSON).content("{\"direction\":\"CREDIT\",\"amount\":0,\"reason\":\"x\"}"), 400);
        assertThat(sd(u)).isEqualTo(600);

        // le client voit les deux opérations dans son historique, le Super Admin dans le sien (avec le motif)
        assertThat(count("SELECT COUNT(*) FROM ledger_journals WHERE journal_type IN ('ADMIN_CREDIT','ADMIN_DEBIT') AND related_reference IN (?, ?)",
                c1.get("reference").asText(), d.get("reference").asText())).isEqualTo(2L);
        JsonNode hist = call(get("/api/v1/admin/finance/adjustments").param("userId", String.valueOf(u)).header("Authorization", su), 200);
        assertThat(hist.size()).isEqualTo(2);
        assertThat(hist.get(0).get("type").asText()).isEqualTo("ADMIN_DEBIT");
        assertThat(hist.get(0).get("description").asText()).isEqualTo("Correction");
        assertThat(hist.get(1).get("description").asText()).isEqualTo("Geste commercial");
        assertThat(count("SELECT COUNT(*) FROM audit_logs WHERE action IN ('BALANCE_ADMIN_CREDIT','BALANCE_ADMIN_DEBIT') AND entity_id = ?",
                String.valueOf(u))).isEqualTo(2L);

        // trésorerie : +600 pour les clients, +600 injectés par KIFAA, grand livre équilibré, bénéfices inchangés
        Map<String, Object> after = engine.platformOverview(day, day);
        assertThat(n(after, "usersAvailable") - n(before, "usersAvailable")).isEqualTo(600);
        assertThat(n(after, "adminAdjustments") - n(before, "adminAdjustments")).isEqualTo(600);
        assertThat(n(after, "profitNet")).isEqualTo(n(before, "profitNet"));
        assertThat(n(after, "ledgerImbalance")).isZero();
    }

    private static long n(Map<String, Object> m, String k) {
        return ((Number) m.get(k)).longValue();
    }
}
