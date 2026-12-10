package com.kifaa.delivery;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeliveryEventRepository extends JpaRepository<DeliveryEvent, Long> {

    List<DeliveryEvent> findByTransactionIdOrderByCreatedAtAsc(Long transactionId);
}
