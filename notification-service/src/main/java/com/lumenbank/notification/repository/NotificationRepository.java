package com.lumenbank.notification.repository;

import com.lumenbank.notification.domain.Notification;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface NotificationRepository extends JpaRepository<Notification, UUID> {

    boolean existsByEventId(String eventId);

    List<Notification> findByClientIdOrderByCreatedAtDesc(String clientId);

    List<Notification> findByClientIdAndReadFlagFalse(String clientId);

    long countByClientIdAndReadFlagFalse(String clientId);
}
