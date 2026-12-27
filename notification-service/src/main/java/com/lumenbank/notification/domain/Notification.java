package com.lumenbank.notification.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "notifications",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_event", columnNames = "event_id"),
        indexes = @Index(name = "idx_notification_client", columnList = "client_id"))
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "event_id", nullable = false, unique = true, length = 64)
    private String eventId;

    @Column(name = "client_id", nullable = false, length = 64)
    private String clientId;

    @Column(name = "client_username", nullable = false, length = 100)
    private String clientUsername;

    @Column(nullable = false, length = 24)
    private String reference;

    @Column(nullable = false, length = 16)
    private String decision;

    @Column(nullable = false, length = 48)
    private String title;

    @Column(nullable = false, length = 800)
    private String message;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "is_read", nullable = false)
    private boolean readFlag;

    @Column(name = "read_at")
    private Instant readAt;

    protected Notification() {
        // JPA
    }

    public Notification(String eventId, String clientId, String clientUsername, String reference,
                        String decision, String title, String message, String reason, Instant createdAt) {
        this.eventId = eventId;
        this.clientId = clientId;
        this.clientUsername = clientUsername;
        this.reference = reference;
        this.decision = decision;
        this.title = title;
        this.message = message;
        this.reason = reason;
        this.createdAt = createdAt;
        this.readFlag = false;
    }

    public void markRead(Instant when) {
        if (!this.readFlag) {
            this.readFlag = true;
            this.readAt = when;
        }
    }

    public UUID getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientUsername() {
        return clientUsername;
    }

    public String getReference() {
        return reference;
    }

    public String getDecision() {
        return decision;
    }

    public String getTitle() {
        return title;
    }

    public String getMessage() {
        return message;
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isReadFlag() {
        return readFlag;
    }

    public Instant getReadAt() {
        return readAt;
    }
}
