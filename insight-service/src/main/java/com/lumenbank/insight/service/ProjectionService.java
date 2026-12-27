package com.lumenbank.insight.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.insight.domain.CreditRequestView;
import com.lumenbank.insight.domain.ProcessedEvent;
import com.lumenbank.insight.domain.ProjectionState;
import com.lumenbank.insight.messaging.CreditEvent;
import com.lumenbank.insight.repository.CreditRequestViewRepository;
import com.lumenbank.insight.repository.ProcessedEventRepository;
import com.lumenbank.insight.repository.ProjectionStateRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;

/**
 * Applies CREDIT_REQUEST_CREATED and CREDIT_REQUEST_DECIDED events to the read model.
 * Every event is archived by eventId; a second delivery of the same eventId is counted and skipped,
 * so Kafka replays and consumer restarts cannot double count dashboard metrics.
 */
@Service
public class ProjectionService {

    private static final Logger log = LoggerFactory.getLogger(ProjectionService.class);

    public enum ApplyOutcome {
        APPLIED_CREATED,
        APPLIED_DECISION,
        DUPLICATE_IGNORED,
        IGNORED_INVALID
    }

    private final ObjectMapper objectMapper;
    private final CreditRequestViewRepository views;
    private final ProcessedEventRepository events;
    private final ProjectionStateRepository states;
    private final Clock clock;

    public ProjectionService(ObjectMapper objectMapper,
                             CreditRequestViewRepository views,
                             ProcessedEventRepository events,
                             ProjectionStateRepository states,
                             Clock clock) {
        this.objectMapper = objectMapper;
        this.views = views;
        this.events = events;
        this.states = states;
        this.clock = clock;
    }

    @Transactional
    public ApplyOutcome apply(String kafkaKey, String payload) {
        CreditEvent event;
        try {
            event = objectMapper.readValue(payload, CreditEvent.class);
        } catch (Exception e) {
            log.warn("Ignoring malformed credit event key={}: {}", kafkaKey, e.getMessage());
            return ApplyOutcome.IGNORED_INVALID;
        }
        if (isBlank(event.eventId()) || isBlank(event.reference())
                || !(CreditEvent.CREATED.equals(event.eventType()) || CreditEvent.DECIDED.equals(event.eventType()))) {
            log.warn("Ignoring unsupported credit event key={} eventId={} type={}",
                    kafkaKey, event.eventId(), event.eventType());
            return ApplyOutcome.IGNORED_INVALID;
        }
        if (CreditEvent.DECIDED.equals(event.eventType())
                && (isBlank(event.decision()) || (!"ACCEPTED".equals(event.decision()) && !"REFUSED".equals(event.decision())))) {
            log.warn("Ignoring decision event with invalid decision eventId={}", event.eventId());
            return ApplyOutcome.IGNORED_INVALID;
        }

        Instant now = clock.instant();
        ProjectionState state = states.findById(ProjectionState.SINGLETON_ID)
                .orElseGet(() -> states.save(new ProjectionState(ProjectionState.SINGLETON_ID)));

        if (events.existsById(event.eventId())) {
            state.recordDuplicate();
            states.save(state);
            log.info("Duplicate credit event ignored eventId={} reference={} duplicatesTotal={}",
                    event.eventId(), event.reference(), state.getDuplicateEventsIgnored());
            return ApplyOutcome.DUPLICATE_IGNORED;
        }

        CreditRequestView view;
        ApplyOutcome outcome;
        String projectedStatus;
        if (CreditEvent.CREATED.equals(event.eventType())) {
            view = views.findById(event.reference())
                    .orElseGet(() -> CreditRequestView.fromCreated(event, now));
            if (view.getStatus() == null) {
                view = CreditRequestView.fromCreated(event, now);
            }
            projectedStatus = view.getStatus();
            outcome = ApplyOutcome.APPLIED_CREATED;
        } else {
            view = views.findById(event.reference())
                    .orElseGet(() -> CreditRequestView.fromDecision(event, now));
            view.applyDecision(event, now);
            projectedStatus = event.decision();
            outcome = ApplyOutcome.APPLIED_DECISION;
        }
        views.save(view);
        events.save(new ProcessedEvent(event, kafkaKey, now, projectedStatus));
        state.recordProcessed(event.occurredAt() == null ? now : event.occurredAt(), now);
        states.save(state);

        log.info("Projection updated outcome={} eventId={} key={} reference={} status={}",
                outcome, event.eventId(), kafkaKey, event.reference(), projectedStatus);
        return outcome;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
