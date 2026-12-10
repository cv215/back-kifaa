package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.AccountDeletionService;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.web.AuthDtos.LoginRequest;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionTermsVersion.DeliveryMode;
import com.kifaa.transaction.service.TransactionService;
import com.kifaa.transaction.service.TransactionService.PartyRole;
import com.kifaa.transaction.service.TransactionService.TermsInput;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Suppression du compte : code e-mail, délai de grâce de 30 jours, récupération à la reconnexion, anonymisation. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AccountDeletionIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @Container
    static final GenericContainer<?> S3 = new GenericContainer<>("pgsty/silo:latest").withCommand("server", "/data")
            .withEnv("MINIO_ROOT_USER", "testaccess").withEnv("MINIO_ROOT_PASSWORD", "testsecret123").withExposedPorts(9000);

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("kifaa.storage.endpoint", () -> "http://" + S3.getHost() + ":" + S3.getMappedPort(9000));
        r.add("kifaa.storage.access-key", () -> "testaccess");
        r.add("kifaa.storage.secret-key", () -> "testsecret123");
    }

    @MockitoBean NotificationSender sender;
    @Autowired AuthService auth;
    @Autowired AccountDeletionService deletion;
    @Autowired UserRepository users;
    @Autowired TransactionService transactions;
    @Autowired JdbcTemplate jdbc;

    private record Account(Long id, String email, String device) {
    }

    private Account newUser(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String email = tag + suffix + "@example.test";
        String device = "dev-" + suffix;
        var t = auth.register(new RegisterRequest(User.AccountType.INDIVIDUAL, "Test", tag, "+2376" + (10000000 + Math.abs(suffix.hashCode() % 89999999)),
                "CM", "Douala", email, "Password123", "fr", null, null, device, null, true), "127.0.0.1", "it");
        User u = users.findById(t.user().id()).orElseThrow();
        u.setEmailVerified(true);
        u.setPhoneVerified(true);
        users.save(u);
        return new Account(u.getId(), email, device);
    }

    /** Dernier code à 6 chiffres envoyé par e-mail à cette adresse. */
    private String lastCode(String email) {
        ArgumentCaptor<String> to = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendEmail(to.capture(), anyString(), body.capture());
        String code = null;
        for (int i = 0; i < to.getAllValues().size(); i++) {
            Matcher m = Pattern.compile("\\b(\\d{6})\\b").matcher(body.getAllValues().get(i));
            if (email.equals(to.getAllValues().get(i)) && m.find()) {
                code = m.group(1);
            }
        }
        assertThat(code).as("code e-mail").isNotNull();
        return code;
    }

    @Test
    void deletionIsReversibleDuringGracePeriodThenAnonymizes() {
        Account a = newUser("leaver");
        assertThat(deletion.check(a.id()).allowed()).isTrue();

        String masked = deletion.sendCode(a.id());
        assertThat(masked).doesNotContain(a.email().substring(1, a.email().indexOf('@') - 1)).endsWith("@example.test");
        assertThatThrownBy(() -> deletion.confirm(a.id(), "000000".equals(lastCode(a.email())) ? "111111" : "000000"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("OTP_INVALID");
        Instant scheduled = deletion.confirm(a.id(), lastCode(a.email()));
        assertThat(scheduled).isAfter(Instant.now().plusSeconds(29L * 86400));
        assertThat(users.findById(a.id()).orElseThrow().getStatus()).isEqualTo(User.Status.PENDING_DELETION);

        // Reconnexion : le bon mot de passe ne suffit pas à ouvrir une session, on propose la récupération.
        assertThatThrownBy(() -> auth.login(new LoginRequest(a.email(), "Password123", a.device(), "it"), "127.0.0.1", "it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("ACCOUNT_DELETION_PENDING");
        // Mauvais mot de passe : aucune information sur l'état du compte.
        assertThatThrownBy(() -> auth.login(new LoginRequest(a.email(), "WrongPass999", a.device(), "it", true), "127.0.0.1", "it"))
                .isInstanceOf(BusinessException.class).extracting("code").isNotEqualTo("ACCOUNT_DELETION_PENDING");
        var resp = auth.login(new LoginRequest(a.email(), "Password123", a.device(), "it", true), "127.0.0.1", "it");
        assertThat(resp.tokens()).isNotNull();
        assertThat(users.findById(a.id()).orElseThrow().getStatus()).isEqualTo(User.Status.ACTIVE);
        assertThat(users.findById(a.id()).orElseThrow().getDeletionScheduledAt()).isNull();

        // Nouvelle demande, puis délai écoulé : la tâche planifiée anonymise le compte.
        deletion.sendCode(a.id());
        deletion.confirm(a.id(), lastCode(a.email()));
        assertThat(deletion.purge(a.id())).as("pas avant l'échéance").isFalse();
        jdbc.update("UPDATE users SET deletion_scheduled_at = UTC_TIMESTAMP(6) - INTERVAL 2 DAY WHERE id = ?", a.id());
        assertThat(deletion.due()).contains(a.id());
        assertThat(deletion.purge(a.id())).isTrue();
        User closed = users.findById(a.id()).orElseThrow();
        assertThat(closed.getStatus()).isEqualTo(User.Status.CLOSED);
        assertThat(closed.getEmail()).isNotEqualTo(a.email()).endsWith("@deleted.invalid");
        assertThatThrownBy(() -> auth.login(new LoginRequest(a.email(), "Password123", a.device(), "it", true), "127.0.0.1", "it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_CREDENTIALS");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE entity_id = ? AND action = 'ACCOUNT_DELETED'",
                Long.class, String.valueOf(a.id()))).isEqualTo(1L);
    }

    @Test
    void deletionIsRefusedWhileATransactionIsInProgress() {
        Account client = newUser("busy");
        Account supplier = newUser("seller");
        Transaction tx = transactions.create(client.id(), PartyRole.CLIENT, users.findById(supplier.id()).orElseThrow().getUserCode(),
                Transaction.Type.PURCHASE, new TermsInput(50_000, "Chaussures", DeliveryMode.HAND_DELIVERY, 2));
        assertThat(tx.getId()).isNotNull();
        var c = deletion.check(client.id());
        assertThat(c.allowed()).isFalse();
        assertThat(c.transactionsInProgress()).isEqualTo(1);
        assertThatThrownBy(() -> deletion.sendCode(supplier.id()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("ACCOUNT_DELETION_BLOCKED");
        assertThat(List.of(client.id(), supplier.id())).allSatisfy(id ->
                assertThat(users.findById(id).orElseThrow().getStatus()).isEqualTo(User.Status.ACTIVE));
    }
}
