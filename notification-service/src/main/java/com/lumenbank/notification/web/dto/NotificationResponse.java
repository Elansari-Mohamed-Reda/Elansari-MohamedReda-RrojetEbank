package com.lumenbank.notification.web.dto;

import com.lumenbank.notification.domain.Notification;

import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(
        UUID id,
        String eventId,
        String reference,
        String decision,
        String title,
        String message,
        String reason,
        Instant createdAt,
        boolean read,
        Instant readAt) {

    public static NotificationResponse from(Notification notification) {
        return new NotificationResponse(
                notification.getId(),
                notification.getEventId(),
                notification.getReference(),
                notification.getDecision(),
                notification.getTitle(),
                notification.getMessage(),
                notification.getReason(),
                notification.getCreatedAt(),
                notification.isReadFlag(),
                notification.getReadAt());
    }
}
