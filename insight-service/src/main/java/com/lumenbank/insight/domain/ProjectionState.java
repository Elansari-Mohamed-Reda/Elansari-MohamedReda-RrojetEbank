package com.lumenbank.insight.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "projection_state")
public class ProjectionState {

    public static final long SINGLETON_ID = 1L;

    @Id
    private Long id;

    @Column(name = "duplicate_events_ignored", nullable = false)
    private long duplicateEventsIgnored;

    @Column(name = "last_event_at")
    private Instant lastEventAt;

    @Column(name = "last_processed_at")
    private Instant lastProcessedAt;

    protected ProjectionState() {
        // JPA
    }

    public ProjectionState(Long id) {
        this.id = id;
    }

    public void recordProcessed(Instant eventAt, Instant now) {
        this.lastEventAt = eventAt;
        this.lastProcessedAt = now;
    }

    public void recordDuplicate() {
        this.duplicateEventsIgnored++;
    }

    public Long getId() {
        return id;
    }

    public long getDuplicateEventsIgnored() {
        return duplicateEventsIgnored;
    }

    public Instant getLastEventAt() {
        return lastEventAt;
    }

    public Instant getLastProcessedAt() {
        return lastProcessedAt;
    }
}
