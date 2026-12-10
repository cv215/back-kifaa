package com.kifaa.transfer;

import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransferRepository extends JpaRepository<Transfer, Long> {

    Optional<Transfer> findBySenderUserIdAndIdempotencyKey(Long senderUserId, String key);

    @Query("select t from Transfer t where t.senderUserId = :uid or t.recipientUserId = :uid order by t.createdAt desc")
    Page<Transfer> findForUser(@Param("uid") Long userId, Pageable pageable);
}
