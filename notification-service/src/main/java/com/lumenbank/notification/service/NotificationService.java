package com.lumenbank.notification.service;

import com.lumenbank.notification.domain.Notification;
import com.lumenbank.notification.repository.NotificationRepository;
import com.lumenbank.notification.service.exception.NotFoundException;
import com.lumenbank.notification.web.dto.NotificationResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class NotificationService {

    private final NotificationRepository repository;
    private final Clock clock;

    public NotificationService(NotificationRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<NotificationResponse> listForClient(String clientId) {
        return repository.findByClientIdOrderByCreatedAtDesc(clientId).stream()
                .map(NotificationResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public long unreadCount(String clientId) {
        return repository.countByClientIdAndReadFlagFalse(clientId);
    }

    @Transactional
    public NotificationResponse markRead(UUID notificationId, String clientId) {
        Notification notification = repository.findById(notificationId)
                .orElseThrow(() -> new NotFoundException("Notification " + notificationId + " was not found."));
        if (!notification.getClientId().equals(clientId)) {
            throw new AccessDeniedException("You can only update your own notifications.");
        }
        notification.markRead(clock.instant());
        return NotificationResponse.from(repository.saveAndFlush(notification));
    }

    @Transactional
    public int markAllRead(String clientId) {
        List<Notification> unread = repository.findByClientIdAndReadFlagFalse(clientId);
        Instant now = clock.instant();
        unread.forEach(notification -> notification.markRead(now));
        repository.saveAll(unread);
        return unread.size();
    }
}
