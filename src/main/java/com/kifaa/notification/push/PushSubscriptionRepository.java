package com.kifaa.notification.push;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    List<PushSubscription> findByUserId(Long userId);

    Optional<PushSubscription> findByEndpointHash(String endpointHash);

    long countByUserId(Long userId);

    void deleteByUserId(Long userId);
}
