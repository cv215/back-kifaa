package com.kifaa.kyc.repository;

import com.kifaa.kyc.domain.IdentityDocument;
import com.kifaa.kyc.domain.IdentityVerification.DocumentType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface IdentityDocumentRepository extends JpaRepository<IdentityDocument, Long> {

    List<IdentityDocument> findByVerificationIdOrderByCreatedAtAsc(Long verificationId);

    Optional<IdentityDocument> findFirstByVerificationIdAndDocumentTypeOrderByCreatedAtDesc(Long verificationId, DocumentType type);

    /** Pièces encore présentes des comptes clôturés avant la date donnée (fin de la durée de conservation). */
    @Query("SELECT d FROM IdentityDocument d WHERE d.purgedAt IS NULL AND d.userId IN ("
            + "SELECT u.id FROM User u WHERE u.status = com.kifaa.identityaccess.domain.User.Status.CLOSED "
            + "AND u.closedAt IS NOT NULL AND u.closedAt < :before)")
    List<IdentityDocument> findExpired(@Param("before") Instant before, Pageable page);
}
