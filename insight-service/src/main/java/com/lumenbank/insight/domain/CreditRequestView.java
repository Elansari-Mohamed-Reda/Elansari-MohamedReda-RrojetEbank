package com.lumenbank.insight.domain;

import com.lumenbank.insight.messaging.CreditEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Materialized read model used by the advisor dashboard. Built exclusively from
 * Kafka events, never from synchronous calls to the credit database.
 */
@Entity
@Table(name = "credit_request_view",
        indexes = {
                @Index(name = "idx_view_deposited", columnList = "deposited_at"),
                @Index(name = "idx_view_status", columnList = "status"),
                @Index(name = "idx_view_client", columnList = "client_id")
        })
public class CreditRequestView {

    @Id
    @Column(length = 24)
    private String reference;

    @Column(name = "request_id", length = 36)
    private String requestId;

    @Column(name = "client_id", nullable = false, length = 64)
    private String clientId;

    @Column(name = "client_username", nullable = false, length = 100)
    private String clientUsername;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "duration_months", nullable = false)
    private Integer durationMonths;

    @Column(nullable = false, length = 16)
    private String channel;

    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "deposited_at", nullable = false)
    private Instant depositedAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by", length = 100)
    private String decidedBy;

    @Column(name = "decision_reason", length = 500)
    private String decisionReason;

    @Column(name = "last_event_id", nullable = false, length = 64)
    private String lastEventId;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected CreditRequestView() {
        // JPA
    }

    public static CreditRequestView fromCreated(CreditEvent event, Instant now) {
        CreditRequestView view = new CreditRequestView();
        view.reference = event.reference();
        view.requestId = event.requestId() == null ? null : event.requestId().toString();
        view.clientId = event.clientId();
        view.clientUsername = event.clientUsername();
        view.amount = event.amount();
        view.durationMonths = event.durationMonths();
        view.channel = event.channel();
        view.status = "PENDING";
        view.depositedAt = event.depositedAt() != null ? event.depositedAt() : event.occurredAt();
        view.lastEventId = event.eventId();
        view.updatedAt = now;
        return view;
    }

    public static CreditRequestView fromDecision(CreditEvent event, Instant now) {
        CreditRequestView view = new CreditRequestView();
        view.reference = event.reference();
        view.requestId = event.requestId() == null ? null : event.requestId().toString();
        view.clientId = event.clientId();
        view.clientUsername = event.clientUsername();
        view.amount = event.amount();
        view.durationMonths = event.durationMonths();
        view.channel = event.channel();
        view.depositedAt = event.depositedAt() != null ? event.depositedAt() : event.occurredAt();
        view.applyDecision(event, now);
        return view;
    }

    public void applyDecision(CreditEvent event, Instant now) {
        this.status = event.decision();
        this.decidedAt = event.decidedAt() != null ? event.decidedAt() : event.occurredAt();
        this.decidedBy = event.decidedBy();
        this.decisionReason = event.reason();
        this.lastEventId = event.eventId();
        this.updatedAt = now;
        if (this.channel == null) {
            this.channel = event.channel();
        }
    }

    public String getReference() {
        return reference;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientUsername() {
        return clientUsername;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public Integer getDurationMonths() {
        return durationMonths;
    }

    public String getChannel() {
        return channel;
    }

    public String getStatus() {
        return status;
    }

    public Instant getDepositedAt() {
        return depositedAt;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public String getDecisionReason() {
        return decisionReason;
    }

    public String getLastEventId() {
        return lastEventId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
