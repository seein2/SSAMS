package com.ssams.notification.repository;

import com.ssams.notification.domain.PushSubscription;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, Long> {

    Optional<PushSubscription> findByDeviceToken(String deviceToken);

    Optional<PushSubscription> findByEndpointHash(String endpointHash);
}
