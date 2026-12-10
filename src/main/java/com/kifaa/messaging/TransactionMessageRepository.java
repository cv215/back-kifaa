package com.kifaa.messaging;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TransactionMessageRepository extends JpaRepository<TransactionMessage, Long> {

    List<TransactionMessage> findTop200ByTransactionIdAndIdGreaterThanOrderByIdAsc(Long transactionId, Long afterId);

    Optional<TransactionMessage> findFirstByTransactionIdOrderByIdDesc(Long transactionId);

    /** Messages non lus par transaction, pour les transactions dont l'utilisateur est partie. */
    @Query(value = "SELECT m.transaction_id AS txId, COUNT(*) AS unread FROM transaction_messages m "
            + "JOIN transactions t ON t.id = m.transaction_id "
            + "LEFT JOIN transaction_message_reads r ON r.user_id = :me AND r.transaction_id = m.transaction_id "
            + "WHERE (t.client_user_id = :me OR t.supplier_user_id = :me) AND m.sender_user_id <> :me "
            + "AND m.id > COALESCE(r.last_read_message_id, 0) GROUP BY m.transaction_id", nativeQuery = true)
    List<Object[]> unreadByTransaction(@Param("me") Long userId);
}
