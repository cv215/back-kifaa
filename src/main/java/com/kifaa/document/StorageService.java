package com.kifaa.document;

import com.kifaa.shared.crypto.DataEncryptionService;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Stockage privé des fichiers des utilisateurs dans MySQL (table stored_files).
 * Chaque fichier est chiffré côté application (AES-256-GCM) AVANT l'écriture : même un accès
 * à la base ou à une sauvegarde ne donne pas accès au contenu des pièces d'identité et des photos.
 * Le fichier chiffré est découpé en morceaux de 256 Ko, pour rester sous la limite max_allowed_packet du serveur.
 * Appelé dans une transaction, l'enregistrement est annulé avec elle : jamais de fichier orphelin.
 */
@Service
public class StorageService {

    static final int CHUNK_BYTES = 256 * 1024;

    private final JdbcTemplate jdbc;
    private final DataEncryptionService crypto;
    private final TransactionTemplate separate;

    public StorageService(JdbcTemplate jdbc, DataEncryptionService crypto, PlatformTransactionManager tx) {
        this.jdbc = jdbc;
        this.crypto = crypto;
        this.separate = new TransactionTemplate(tx);
        this.separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void putEncrypted(String key, byte[] content) {
        byte[] sealed = crypto.encryptBytes(content);
        List<Object[]> rows = new ArrayList<>();
        for (int off = 0, n = 0; off < sealed.length; off += CHUNK_BYTES, n++) {
            rows.add(new Object[] {key, n, Arrays.copyOfRange(sealed, off, Math.min(sealed.length, off + CHUNK_BYTES))});
        }
        jdbc.update("DELETE FROM stored_files WHERE object_key = ?", key);
        jdbc.batchUpdate("INSERT INTO stored_files (object_key, chunk_no, content) VALUES (?, ?, ?)", rows);
    }

    public byte[] getDecrypted(String key) {
        ByteArrayOutputStream sealed = new ByteArrayOutputStream();
        jdbc.query("SELECT content FROM stored_files WHERE object_key = ? ORDER BY chunk_no",
                rs -> { sealed.writeBytes(rs.getBytes(1)); }, key);
        if (sealed.size() == 0) {
            throw new StoredFileNotFoundException(key);
        }
        return crypto.decryptBytes(sealed.toByteArray());
    }

    /**
     * Suppression dans sa propre transaction : les appelants l'exécutent souvent après la validation de la leur
     * (afterCommit), où une écriture sur la connexion d'origine ne serait jamais validée.
     */
    public void delete(String key) {
        separate.executeWithoutResult(s -> jdbc.update("DELETE FROM stored_files WHERE object_key = ?", key));
    }

    /** Fichier absent : traité comme une erreur interne (une référence en base pointe toujours vers un fichier). */
    public static class StoredFileNotFoundException extends RuntimeException {
        public StoredFileNotFoundException(String key) {
            super("Stored file not found: " + key);
        }
    }
}
