package com.lumenbank.credit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "credit_requests",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_credit_reference", columnNames = "reference"),
                @UniqueConstraint(name = "uk_credit_client_idempotency", columnNames = {"client_id", "idempotency_key"})
        },
        indexes = {
                @Index(name = "idx_credit_client", columnList = "client_id"),
                @Index(name = "idx_credit_deposited", columnList = "created_at")
        })
public class CreditRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true, length = 24)
    private String reference;

    @Column(name = "client_id", nullable = false, length = 64)
    private String clientId;

    @Column(name = "client_username", nullable = false, length = 100)
    private String clientUsername;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal amount;

    @Column(name = "duration_months", nullable = false)
    private Integer durationMonths;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CreditChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CreditStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decided_by", length = 100)
    private String decidedBy;

    @Column(name = "decision_reason", length = 500)
    private String decisionReason;

    @Column(name = "idempotency_key", length = 120)
    private String idempotencyKey;

    @Version
    private Long version;

    protected CreditRequest() {
        // JPA
    }

    public CreditRequest(String reference, String clientId, String clientUsername, BigDecimal amount,
                         Integer durationMonths, CreditChannel channel, Instant createdAt,
                         String idempotencyKey) {
        this.reference = reference;
        this.clientId = clientId;
        this.clientUsername = clientUsername;
        this.amount = amount;
        this.durationMonths = durationMonths;
        this.channel = channel;
        this.status = CreditStatus.PENDING;
        this.createdAt = createdAt;
        this.idempotencyKey = idempotencyKey;
    }

    public void recordDecision(Decision decision, String reason, String advisorUsername, Instant when) {
        if (this.status != CreditStatus.PENDING) {
            throw new IllegalStateException("Only pending requests can be decided.");
        }
        if (decision == null) {
            throw new IllegalArgumentException("Decision is required.");
        }
        this.status = decision == Decision.ACCEPTED ? CreditStatus.ACCEPTED : CreditStatus.REFUSED;
        this.decisionReason = reason;
        this.decidedBy = advisorUsername;
        this.decidedAt = when;
    }

    public UUID getId() {
        return id;
    }

    public String getReference() {
        return reference;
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

    public CreditChannel getChannel() {
        return channel;
    }

    public CreditStatus getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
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

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Long getVersion() {
        return version;
    }
}
