package com.kifaa.identityaccess.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Dernière activité de chaque compte (pour « en ligne » et le suivi des utilisateurs actifs), écrite au plus une fois par minute. */
@Service
public class PresenceService {

    private static final Logger log = LoggerFactory.getLogger(PresenceService.class);
    private static final long WRITE_EVERY_MS = 60_000;
    private final JdbcTemplate jdbc;
    private final Map<Long, Long> lastWrite = new ConcurrentHashMap<>();

    public PresenceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void seen(Long userId) {
        long now = System.currentTimeMillis();
        Long prev = lastWrite.get(userId);
        if (prev != null && now - prev < WRITE_EVERY_MS) {
            return;
        }
        lastWrite.put(userId, now);
        try {
            jdbc.update("UPDATE users SET last_seen_at = UTC_TIMESTAMP(6) WHERE id = ?", userId);
        } catch (RuntimeException e) {
            log.debug("Presence not recorded: {}", e.getMessage());
        }
        if (lastWrite.size() > 50_000) {
            lastWrite.clear();
        }
    }
}
