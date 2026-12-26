package com.kifaa.delivery.arrival;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DeliveryArrivalRepository extends JpaRepository<DeliveryArrival, Long> {

    List<DeliveryArrival> findByTransactionIdOrderByIdAsc(Long transactionId);
}
