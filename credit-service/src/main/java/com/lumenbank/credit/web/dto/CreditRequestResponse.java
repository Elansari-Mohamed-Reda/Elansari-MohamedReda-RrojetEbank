package com.lumenbank.credit.web.dto;

import com.lumenbank.credit.domain.CreditRequest;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

public record CreditRequestResponse(
        String reference,
        String status,
        String channel,
        BigDecimal amount,
        Integer durationMonths,
        String clientUsername,
        Instant depositedAt,
        Instant decidedAt,
        String decidedBy,
        String decisionReason,
        Double decisionDelaySeconds) {

    public static CreditRequestResponse from(CreditRequest request) {
        Double delay = null;
        if (request.getDecidedAt() != null) {
            delay = Math.round(Duration.between(request.getCreatedAt(), request.getDecidedAt()).toMillis() / 100.0) / 10.0;
        }
        return new CreditRequestResponse(
                request.getReference(),
                request.getStatus().name(),
                request.getChannel().name(),
                request.getAmount(),
                request.getDurationMonths(),
                request.getClientUsername(),
                request.getCreatedAt(),
                request.getDecidedAt(),
                request.getDecidedBy(),
                request.getDecisionReason(),
                delay);
    }
}
