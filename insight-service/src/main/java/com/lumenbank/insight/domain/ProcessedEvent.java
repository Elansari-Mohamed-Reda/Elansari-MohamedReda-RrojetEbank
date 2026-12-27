package com.lumenbank.insight.domain;

import com.lumenbank.insight.messaging.CreditEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Durable audit log of every distinct Kafka event applied to the projection.
 * The primary key is the event UUID, which makes replays idempotent at the database level.
 */
@Entity
@Table(name = "processed_events",
        indexes = {
                @Index(name = "idx_event_reference", columnList = "reference"),
                @Index(name = "idx_event_received", columnList = "received_at")
        })
public class ProcessedEvent {

    @Id
    @Column(name = "event_id", length = 64)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 40)
    private String eventType;

    @Column(nullable = false, length = 24)
    private String reference;

    @Column(name = "kafka_key", length = 64)
    private String kafkaKey;

    @Column(length = 16)
    private String channel;

    @Column(name = "event_timestamp", nullable = false)
    private Instant eventTimestamp;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "projected_status", nullable = false, length = 16)
    private String projectedStatus;

    protected ProcessedEvent() {
        // JPA
    }

    public ProcessedEvent(CreditEvent event, String kafkaKey, Instant receivedAt, String projectedStatus) {
        this.eventId = event.eventId();
        this.eventType = event.eventType();
        this.reference = event.reference();
        this.kafkaKey = kafkaKey;
        this.channel = event.channel();
        this.eventTimestamp = event.occurredAt() != null ? event.occurredAt() : receivedAt;
        this.receivedAt = receivedAt;
        this.projectedStatus = projectedStatus;
    }

    public String getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public String getReference() {
        return reference;
    }

    public String getKafkaKey() {
        return kafkaKey;
    }

    public String getChannel() {
        return channel;
    }

    public Instant getEventTimestamp() {
        return eventTimestamp;
    }

    public Instant getReceivedAt() {
        return receivedAt;
    }

    public String getProjectedStatus() {
        return projectedStatus;
    }
}
