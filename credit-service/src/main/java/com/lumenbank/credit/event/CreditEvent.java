package com.lumenbank.credit.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.lumenbank.credit.domain.CreditRequest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record CreditEvent(
        String eventId,
        String eventType,
        String reference,
        Instant occurredAt,
        UUID requestId,
        String clientId,
        String clientUsername,
        BigDecimal amount,
        Integer durationMonths,
        String channel,
        Instant depositedAt,
        String decision,
        String reason,
        String decidedBy,
        Instant decidedAt) {

    public static final String CREATED = "CREDIT_REQUEST_CREATED";
    public static final String DECIDED = "CREDIT_REQUEST_DECIDED";

    public static CreditEvent created(CreditRequest request, String eventId, Instant now) {
        return new CreditEvent(
                eventId,
                CREATED,
                request.getReference(),
                now,
                request.getId(),
                request.getClientId(),
                request.getClientUsername(),
                request.getAmount(),
                request.getDurationMonths(),
                request.getChannel().name(),
                request.getCreatedAt(),
                null, null, null, null);
    }

    public static CreditEvent decided(CreditRequest request, String eventId, Instant now) {
        return new CreditEvent(
                eventId,
                DECIDED,
                request.getReference(),
                now,
                request.getId(),
                request.getClientId(),
                request.getClientUsername(),
                request.getAmount(),
                request.getDurationMonths(),
                request.getChannel().name(),
                request.getCreatedAt(),
                request.getStatus().name(),
                request.getDecisionReason(),
                request.getDecidedBy(),
                request.getDecidedAt());
    }
}
