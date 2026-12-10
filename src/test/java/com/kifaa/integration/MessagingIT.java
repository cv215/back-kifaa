package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.identityaccess.domain.User;
import com.kifaa.identityaccess.repository.UserRepository;
import com.kifaa.identityaccess.service.AuthService;
import com.kifaa.identityaccess.web.AuthDtos.RegisterRequest;
import com.kifaa.messaging.MessagingService;
import com.kifaa.messaging.MessagingService.Upload;
import com.kifaa.shared.error.BusinessException;
import com.kifaa.transaction.domain.Transaction;
import com.kifaa.transaction.domain.TransactionTermsVersion.DeliveryMode;
import com.kifaa.transaction.service.TransactionService;
import com.kifaa.transaction.service.TransactionService.PartyRole;
import com.kifaa.transaction.service.TransactionService.TermsInput;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Messagerie transactionnelle : accès réservé aux parties, pièces jointes chiffrées, messages en ajout seul. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class MessagingIT {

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

    @Autowired AuthService auth;
    @Autowired UserRepository users;
    @Autowired TransactionService transactions;
    @Autowired MessagingService messaging;
    @Autowired JdbcTemplate jdbc;

    private Long newUser(String tag) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        var t = auth.register(new RegisterRequest(User.AccountType.INDIVIDUAL, "Test", tag, "+2376" + (10000000 + Math.abs(suffix.hashCode() % 89999999)),
                "CM", "Douala", tag + suffix + "@example.test", "Password123", "fr", null, null, "dev-" + suffix, null, true), "127.0.0.1", "it");
        User u = users.findById(t.user().id()).orElseThrow();
        u.setEmailVerified(true);
        u.setPhoneVerified(true);
        users.save(u);
        return u.getId();
    }

    @Test
    void partiesExchangeMessagesWithEncryptedAttachments() {
        Long client = newUser("client");
        Long supplier = newUser("supplier");
        Long outsider = newUser("outsider");
        Transaction tx = transactions.create(client, PartyRole.CLIENT, users.findById(supplier).orElseThrow().getUserCode(),
                Transaction.Type.PURCHASE, new TermsInput(50_000, "Chaussures", DeliveryMode.HAND_DELIVERY, 2));

        byte[] png = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4};
        var m1 = messaging.post(client, tx.getId(), "Bonjour, voici la photo du modèle.", List.of(new Upload("modele.png", png)));
        messaging.post(supplier, tx.getId(), "Bien reçu, je l'ai en stock.", List.of());

        // Compteur de non-lus : le fournisseur a lu en répondant, le client a un message non lu.
        assertThat(messaging.unread(client)).containsEntry(tx.getId(), 1L);
        assertThat(messaging.unread(supplier)).doesNotContainKey(tx.getId());
        messaging.markRead(client, tx.getId());
        assertThat(messaging.unread(client)).doesNotContainKey(tx.getId());

        var thread = messaging.thread(supplier, false, tx.getId(), 0);
        assertThat(thread.messages()).hasSize(2);
        var att = thread.attachments().get(m1.getId()).get(0);
        assertThat(att.getContentType()).isEqualTo("image/png");
        // Le fichier est restitué à l'identique (déchiffré) à l'autre partie.
        assertThat(messaging.attachment(supplier, false, tx.getId(), att.getId()).data()).isEqualTo(png);

        // Un tiers ne voit ni la conversation ni les pièces jointes ; il ne peut pas écrire.
        assertThatThrownBy(() -> messaging.thread(outsider, false, tx.getId(), 0))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("TRANSACTION_NOT_FOUND");
        assertThatThrownBy(() -> messaging.post(outsider, tx.getId(), "spam", List.of()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("TRANSACTION_NOT_FOUND");
        assertThatThrownBy(() -> messaging.attachment(outsider, false, tx.getId(), att.getId()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("TRANSACTION_NOT_FOUND");

        // Fichiers refusés : vide, type non autorisé, message vide.
        assertThatThrownBy(() -> messaging.post(client, tx.getId(), null, List.of(new Upload("x.exe", new byte[] {'M', 'Z', 0, 0}))))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("ATTACHMENT_TYPE_NOT_ALLOWED");
        assertThatThrownBy(() -> messaging.post(client, tx.getId(), "   ", List.of()))
                .isInstanceOf(BusinessException.class).extracting("code").isEqualTo("MESSAGE_EMPTY");

        // Preuves : la base refuse toute modification ou suppression d'un message.
        assertThatThrownBy(() -> jdbc.update("UPDATE transaction_messages SET body = 'modifié' WHERE id = ?", m1.getId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM transaction_messages WHERE id = ?", m1.getId()))
                .hasMessageContaining("append-only");
    }
}
