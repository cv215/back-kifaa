package com.kifaa.identityaccess.repository;

import com.kifaa.identityaccess.domain.OtpChallenge;
import com.kifaa.identityaccess.domain.OtpChallenge.Purpose;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OtpChallengeRepository extends JpaRepository<OtpChallenge, Long> {

    Optional<OtpChallenge> findFirstByUserIdAndPurposeAndConsumedAtIsNullOrderByCreatedAtDesc(Long userId, Purpose purpose);

    @Query("select count(o) from OtpChallenge o where o.userId = :userId and o.purpose = :purpose and o.createdAt > :since")
    long countRecent(@Param("userId") Long userId, @Param("purpose") Purpose purpose, @Param("since") Instant since);
}
