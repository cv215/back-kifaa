package com.kifaa.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.kifaa.document.StorageService;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Fichiers des utilisateurs dans MySQL : contenu chiffré en base, relecture à l'identique, suppression fiable. */
@SpringBootTest
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class StoredFilesIT {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4").withDatabaseName("kifaa")
            .withCommand("--log-bin-trust-function-creators=1");

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", MYSQL::getJdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
    }

    @Autowired StorageService storage;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate tx;

    private byte[] raw(String key) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        jdbc.query("SELECT content FROM stored_files WHERE object_key = ? ORDER BY chunk_no", rs -> { out.writeBytes(rs.getBytes(1)); }, key);
        return out.toByteArray();
    }

    private int count(String key) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM stored_files WHERE object_key = ?", Integer.class, key);
    }

    @Test
    void contentIsEncryptedAtRestAndReadBackIdentically() {
        byte[] doc = "CNI 123456789 - NOM PRENOM".getBytes(StandardCharsets.UTF_8);
        storage.putEncrypted("kyc/1/doc", doc);

        byte[] stored = raw("kyc/1/doc");
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("CNI 123456789");
        assertThat(stored.length).isGreaterThan(doc.length); // IV + tag GCM
        assertThat(storage.getDecrypted("kyc/1/doc")).isEqualTo(doc);
    }

    @Test
    void largeFileFitsInTheDatabase() {
        byte[] video = new byte[25 * 1024 * 1024];
        new java.util.Random(1).nextBytes(video);
        storage.putEncrypted("messages/1/video", video);
        assertThat(storage.getDecrypted("messages/1/video")).isEqualTo(video);
        assertThat(count("messages/1/video")).isGreaterThan(100); // découpé en morceaux de 256 Ko
        storage.putEncrypted("messages/1/video", new byte[] {7}); // remplacement : plus aucun ancien morceau
        assertThat(count("messages/1/video")).isEqualTo(1);
        assertThat(storage.getDecrypted("messages/1/video")).containsExactly(7);
        storage.delete("messages/1/video");
        assertThat(count("messages/1/video")).isZero();
    }

    @Test
    void writeIsRolledBackWithItsTransaction() {
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> {
            storage.putEncrypted("proofs/1/a", new byte[] {1, 2, 3});
            throw new IllegalStateException("échec métier");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(count("proofs/1/a")).isZero();
    }

    @Test
    void deletionAfterCommitIsReallyApplied() {
        storage.putEncrypted("avatars/1/old", new byte[] {9});
        tx.executeWithoutResult(s -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                storage.delete("avatars/1/old");
            }
        }));
        assertThat(count("avatars/1/old")).isZero();
    }

    @Test
    void missingFileIsAnError() {
        assertThatThrownBy(() -> storage.getDecrypted("nope")).isInstanceOf(StorageService.StoredFileNotFoundException.class);
    }
}
