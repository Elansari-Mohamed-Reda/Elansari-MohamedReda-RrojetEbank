package com.lumenbank.insight.web.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class InsightDtos {

    private InsightDtos() {
    }

    public record ChannelMetrics(long total, long pending, long accepted, long refused) {
    }

    public record ProjectionSnapshot(
            long eventsProcessed,
            long requestsProjected,
            long duplicateEventsIgnored,
            Instant lastEventAt,
            Instant lastProcessedAt,
            String consumerGroup,
            String topic) {
    }

    public record DashboardResponse(
            Instant generatedAt,
            Instant from,
            Instant to,
            long total,
            long pending,
            long accepted,
            long refused,
            long processed,
            Double averageDecisionDelaySeconds,
            Map<String, ChannelMetrics> byChannel,
            ProjectionSnapshot projection) {
    }

    public record EventLogResponse(
            String eventId,
            String eventType,
            String reference,
            String kafkaKey,
            String channel,
            Instant eventTimestamp,
            Instant receivedAt,
            String projectedStatus) {
    }

    public record TimelineEventResponse(
            String eventId,
            String eventType,
            Instant occurredAt,
            Instant receivedAt,
            String status,
            String summary) {
    }

    public record RequestTimelineResponse(
            String reference,
            String clientUsername,
            String channel,
            BigDecimal amount,
            Integer durationMonths,
            String status,
            Instant depositedAt,
            Instant decidedAt,
            String decidedBy,
            String decisionReason,
            List<TimelineEventResponse> events) {
    }

    public record ProjectionStatusResponse(
            long eventsProcessed,
            long requestsProjected,
            long duplicateEventsIgnored,
            Instant lastEventAt,
            Instant lastProcessedAt,
            String consumerGroup,
            String topic) {
    }
}
