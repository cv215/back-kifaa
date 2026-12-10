package com.kifaa.identityaccess.repository;

import com.kifaa.identityaccess.domain.TrustedDevice;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TrustedDeviceRepository extends JpaRepository<TrustedDevice, Long> {

    Optional<TrustedDevice> findByUserIdAndDeviceId(Long userId, String deviceId);

    List<TrustedDevice> findByUserIdOrderByLastSeenAtDesc(Long userId);
}
