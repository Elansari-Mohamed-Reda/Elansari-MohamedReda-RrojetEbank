package com.lumenbank.insight.service;

import com.lumenbank.insight.domain.CreditRequestView;
import com.lumenbank.insight.domain.ProcessedEvent;
import com.lumenbank.insight.domain.ProjectionState;
import com.lumenbank.insight.messaging.CreditEvent;
import com.lumenbank.insight.repository.CreditRequestViewRepository;
import com.lumenbank.insight.repository.ProcessedEventRepository;
import com.lumenbank.insight.repository.ProjectionStateRepository;
import com.lumenbank.insight.service.exception.NotFoundException;
import com.lumenbank.insight.web.dto.InsightDtos.ChannelMetrics;
import com.lumenbank.insight.web.dto.InsightDtos.DashboardResponse;
import com.lumenbank.insight.web.dto.InsightDtos.EventLogResponse;
import com.lumenbank.insight.web.dto.InsightDtos.ProjectionSnapshot;
import com.lumenbank.insight.web.dto.InsightDtos.ProjectionStatusResponse;
import com.lumenbank.insight.web.dto.InsightDtos.RequestTimelineResponse;
import com.lumenbank.insight.web.dto.InsightDtos.TimelineEventResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class DashboardService {

    private static final List<String> CHANNELS = List.of("WEB", "TELEGRAM");

    private final CreditRequestViewRepository views;
    private final ProcessedEventRepository events;
    private final ProjectionStateRepository states;
    private final Clock clock;
    private final String consumerGroup;
    private final String topic;

    public DashboardService(CreditRequestViewRepository views,
                            ProcessedEventRepository events,
                            ProjectionStateRepository states,
                            Clock clock,
                            @Value("${spring.kafka.consumer.group-id}") String consumerGroup,
                            @Value("${lumen.kafka.topic}") String topic) {
        this.views = views;
        this.events = events;
        this.states = states;
        this.clock = clock;
        this.consumerGroup = consumerGroup;
        this.topic = topic;
    }

    @Transactional(readOnly = true)
    public DashboardResponse dashboard(Instant from, Instant to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("'from' must be before or equal to 'to'.");
        }
        List<CreditRequestView> matching = views.findAll().stream()
                .filter(view -> withinDepositPeriod(view.getDepositedAt(), from, to))
                .toList();

        long pending = 0;
        long accepted = 0;
        long refused = 0;
        long delaySampleCount = 0;
        double delaySecondsTotal = 0;
        Map<String, long[]> channelTotals = new LinkedHashMap<>();
        for (String channel : CHANNELS) {
            channelTotals.put(channel, new long[4]);
        }

        for (CreditRequestView view : matching) {
            long[] channelCounts = channelTotals.computeIfAbsent(view.getChannel(), key -> new long[4]);
            channelCounts[0]++;
            switch (view.getStatus()) {
                case "PENDING" -> pending++;
                case "ACCEPTED" -> accepted++;
                case "REFUSED" -> refused++;
                default -> {
                }
            }
            int index = switch (view.getStatus()) {
                case "PENDING" -> 1;
                case "ACCEPTED" -> 2;
                case "REFUSED" -> 3;
                default -> -1;
            };
            if (index > 0) {
                channelCounts[index]++;
            }
            if (view.getDecidedAt() != null && view.getDepositedAt() != null
                    && ("ACCEPTED".equals(view.getStatus()) || "REFUSED".equals(view.getStatus()))) {
                delaySecondsTotal += Duration.between(view.getDepositedAt(), view.getDecidedAt()).toMillis() / 1000.0;
                delaySampleCount++;
            }
        }

        Map<String, ChannelMetrics> byChannel = new LinkedHashMap<>();
        channelTotals.forEach((channel, counts) -> byChannel.put(channel,
                new ChannelMetrics(counts[0], counts[1], counts[2], counts[3])));

        long processed = accepted + refused;
        Double averageDelay = delaySampleCount == 0 ? null
                : Math.round((delaySecondsTotal / delaySampleCount) * 10.0) / 10.0;

        return new DashboardResponse(
                clock.instant(), from, to,
                matching.size(), pending, accepted, refused, processed,
                averageDelay, byChannel, snapshot());
    }

    @Transactional(readOnly = true)
    public List<EventLogResponse> recentEvents(int requestedLimit) {
        int limit = Math.max(1, Math.min(requestedLimit, 100));
        return events.findAll(PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "receivedAt")))
                .map(this::toEventLog)
                .getContent();
    }

    @Transactional(readOnly = true)
    public RequestTimelineResponse timeline(String rawReference) {
        String reference = rawReference == null ? "" : rawReference.trim().toUpperCase(Locale.ROOT);
        CreditRequestView view = views.findById(reference)
                .orElseThrow(() -> new NotFoundException(
                        "Credit request " + reference + " is not in the projection yet. Check Kafka consumption or reference."));
        List<TimelineEventResponse> timeline = events.findByReferenceOrderByReceivedAtAsc(reference).stream()
                .map(event -> toTimelineEvent(event, view))
                .toList();
        return new RequestTimelineResponse(
                view.getReference(), view.getClientUsername(), view.getChannel(), view.getAmount(),
                view.getDurationMonths(), view.getStatus(), view.getDepositedAt(), view.getDecidedAt(),
                view.getDecidedBy(), view.getDecisionReason(), timeline);
    }

    @Transactional(readOnly = true)
    public ProjectionStatusResponse status() {
        ProjectionSnapshot snapshot = snapshot();
        return new ProjectionStatusResponse(
                snapshot.eventsProcessed(), snapshot.requestsProjected(), snapshot.duplicateEventsIgnored(),
                snapshot.lastEventAt(), snapshot.lastProcessedAt(), snapshot.consumerGroup(), snapshot.topic());
    }

    private ProjectionSnapshot snapshot() {
        ProjectionState state = states.findById(ProjectionState.SINGLETON_ID).orElse(null);
        return new ProjectionSnapshot(
                events.count(),
                views.count(),
                state == null ? 0 : state.getDuplicateEventsIgnored(),
                state == null ? null : state.getLastEventAt(),
                state == null ? null : state.getLastProcessedAt(),
                consumerGroup,
                topic);
    }

    private EventLogResponse toEventLog(ProcessedEvent event) {
        return new EventLogResponse(
                event.getEventId(), event.getEventType(), event.getReference(), event.getKafkaKey(),
                event.getChannel(), event.getEventTimestamp(), event.getReceivedAt(), event.getProjectedStatus());
    }

    private TimelineEventResponse toTimelineEvent(ProcessedEvent event, CreditRequestView view) {
        String status;
        String summary;
        if (CreditEvent.CREATED.equals(event.getEventType())) {
            status = "PENDING";
            summary = "Credit request deposited through the " + view.getChannel() + " channel.";
        } else {
            status = event.getProjectedStatus();
            summary = "Advisor decision recorded: " + event.getProjectedStatus()
                    + (view.getDecidedBy() == null ? "." : " by " + view.getDecidedBy() + ".");
        }
        return new TimelineEventResponse(
                event.getEventId(), event.getEventType(), event.getEventTimestamp(),
                event.getReceivedAt(), status, summary);
    }

    private boolean withinDepositPeriod(Instant depositedAt, Instant from, Instant to) {
        if (depositedAt == null) {
            return false;
        }
        if (from != null && depositedAt.isBefore(from)) {
            return false;
        }
        return to == null || !depositedAt.isAfter(to);
    }
}
