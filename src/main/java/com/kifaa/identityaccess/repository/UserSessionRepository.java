package com.kifaa.identityaccess.repository;

import com.kifaa.identityaccess.domain.UserSession;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

public interface UserSessionRepository extends JpaRepository<UserSession, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<UserSession> findByRefreshTokenHash(String hash);

    List<UserSession> findByUserIdOrderByCreatedAtDesc(Long userId);

    @Query("select count(s) > 0 from UserSession s, User u where s.id = :sid and u.id = s.userId "
            + "and s.revokedAt is null and s.expiresAt > :now and u.status = :active")
    boolean isSessionActive(@Param("sid") Long sessionId, @Param("now") Instant now,
                            @Param("active") com.kifaa.identityaccess.domain.User.Status active);

    @Modifying
    @Query("update UserSession s set s.revokedAt = :now where s.userId = :userId and s.revokedAt is null")
    int revokeAll(@Param("userId") Long userId, @Param("now") Instant now);
}
