package com.lumenbank.notification.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CreditEvent(
        String eventId,
        String eventType,
        String reference,
        Instant occurredAt,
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

    public static final String DECIDED = "CREDIT_REQUEST_DECIDED";
}
