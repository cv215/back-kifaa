package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.service.StaffAdminService;
import com.kifaa.identityaccess.web.AuthDtos.ChangePasswordRequest;
import com.kifaa.identityaccess.web.AuthDtos.LoginRequest;
import com.kifaa.notification.NotificationSender;
import com.kifaa.shared.error.BusinessException;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Création d'un membre du personnel : mot de passe provisoire envoyé par e-mail, changement obligatoire, rôles limités. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class StaffOnboardingIT {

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
    @Autowired StaffAdminService staff;
    @Autowired AuthService auth;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String passwordSentTo(String email) {
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(sender, atLeastOnce()).sendEmail(eq(email), anyString(), body.capture());
        Matcher m = Pattern.compile("Mot de passe provisoire : (\\S+)").matcher(body.getValue());
        assertThat(m.find()).as("mot de passe dans l'e-mail").isTrue();
        return m.group(1);
    }

    @Test
    void newStaffReceivesTemporaryPasswordByEmailAndMustChangeIt() {
        String email = "agent" + UUID.randomUUID().toString().substring(0, 6) + "@gmail.test";
        var created = staff.createStaff(null, email, "+2376" + (50000000 + (int) (Math.random() * 9_000_000)), "Awa", "Agent",
                Set.of("VERIFICATION_AGENT"));
        assertThat(created.sentTo()).startsWith(email.substring(0, 1)).contains("***").endsWith("@gmail.test");
        String temp = passwordSentTo(email);

        // Première connexion : session ouverte mais changement de mot de passe exigé ; seules les permissions du rôle.
        var first = auth.login(new LoginRequest(email, temp, "dev-staff", "it"), "127.0.0.1", "it").tokens();
        assertThat(first.mustChangePassword()).isTrue();
        assertThat(first.user().permissions()).contains("KYC_REVIEW").doesNotContain("STAFF_MANAGE", "CONFIG_APPROVE", "FINANCE_READ");
        Long sessionId = jdbc.queryForObject("SELECT MAX(id) FROM user_sessions WHERE user_id = ?", Long.class, first.user().id());
        auth.changePassword(first.user().id(), sessionId, new ChangePasswordRequest(temp, "MonPropreMdp2026!"));
        var second = auth.login(new LoginRequest(email, "MonPropreMdp2026!", "dev-staff", "it"), "127.0.0.1", "it").tokens();
        assertThat(second.mustChangePassword()).isFalse();

        // Nouveau mot de passe envoyé par le super administrateur : l'ancien ne fonctionne plus.
        staff.resetStaffPassword(null, created.id());
        String temp2 = passwordSentTo(email);
        assertThat(temp2).isNotEqualTo(temp);
        assertThatThrownBy(() -> auth.login(new LoginRequest(email, "MonPropreMdp2026!", "dev-staff", "it"), "127.0.0.1", "it"))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("INVALID_CREDENTIALS");
        assertThat(auth.login(new LoginRequest(email, temp2, "dev-staff", "it"), "127.0.0.1", "it").tokens().mustChangePassword()).isTrue();
    }
}
