package com.lumenbank.notification.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.lumenbank.notification.domain.Notification;
import com.lumenbank.notification.messaging.CreditEvent;
import com.lumenbank.notification.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;

/**
 * Idempotent ingestion of credit events. Only CREDIT_REQUEST_DECIDED events become
 * client-visible notifications; eventId is the deduplication key backed by a DB unique constraint.
 */
@Service
public class NotificationIngestService {

    private static final Logger log = LoggerFactory.getLogger(NotificationIngestService.class);

    public enum IngestOutcome {
        CREATED,
        DUPLICATE_IGNORED,
        IGNORED_NOT_DECISION,
        IGNORED_INVALID
    }

    private final NotificationRepository repository;
    private final ObjectMapper objectMapper;

    public NotificationIngestService(NotificationRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public IngestOutcome ingest(String kafkaKey, String payload) {
        CreditEvent event;
        try {
            event = objectMapper.readValue(payload, CreditEvent.class);
        } catch (Exception e) {
            log.warn("Ignoring malformed credit event key={}: {}", kafkaKey, e.getMessage());
            return IngestOutcome.IGNORED_INVALID;
        }
        if (!CreditEvent.DECIDED.equals(event.eventType())) {
            return IngestOutcome.IGNORED_NOT_DECISION;
        }
        if (isBlank(event.eventId()) || isBlank(event.reference()) || isBlank(event.clientId())
                || isBlank(event.decision()) || isBlank(event.reason())) {
            log.warn("Ignoring incomplete decision event key={} eventId={}", kafkaKey, event.eventId());
            return IngestOutcome.IGNORED_INVALID;
        }
        if (repository.existsByEventId(event.eventId())) {
            log.info("Duplicate decision event ignored eventId={} reference={}", event.eventId(), event.reference());
            return IngestOutcome.DUPLICATE_IGNORED;
        }

        boolean accepted = "ACCEPTED".equals(event.decision());
        boolean refused = "REFUSED".equals(event.decision());
        if (!accepted && !refused) {
            log.warn("Ignoring decision event with unknown decision={} eventId={}", event.decision(), event.eventId());
            return IngestOutcome.IGNORED_INVALID;
        }

        String title = accepted ? "Credit request accepted" : "Credit request refused";
        String message = "Your credit request " + event.reference()
                + " for MAD " + formatAmount(event.amount())
                + " over " + event.durationMonths() + " months was "
                + (accepted ? "accepted" : "refused")
                + ". Advisor reason: " + event.reason().trim();
        Instant createdAt = event.decidedAt() != null ? event.decidedAt()
                : event.occurredAt() != null ? event.occurredAt() : Instant.now();

        Notification notification = new Notification(
                event.eventId(),
                event.clientId(),
                isBlank(event.clientUsername()) ? event.clientId() : event.clientUsername(),
                event.reference(),
                event.decision(),
                title,
                message,
                event.reason().trim(),
                createdAt);
        try {
            repository.saveAndFlush(notification);
            log.info("Notification created eventId={} reference={} clientId={} decision={}",
                    event.eventId(), event.reference(), event.clientId(), event.decision());
            return IngestOutcome.CREATED;
        } catch (DataIntegrityViolationException e) {
            // The unique constraint is the final guard if two deliveries race each other.
            log.info("Duplicate decision event blocked by unique constraint eventId={}", event.eventId());
            return IngestOutcome.DUPLICATE_IGNORED;
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String formatAmount(BigDecimal amount) {
        if (amount == null) {
            return "0.00";
        }
        return String.format(Locale.US, "%,.2f", amount.setScale(2, RoundingMode.HALF_UP));
    }
}
