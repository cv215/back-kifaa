package com.kifaa.payment.repository;

import com.kifaa.payment.domain.PaymentWebhookEvent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentWebhookEventRepository extends JpaRepository<PaymentWebhookEvent, Long> {

    boolean existsByProviderCodeAndEventId(String providerCode, String eventId);
}
