package com.lumenbank.credit.event;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Local/test fallback when Kafka publishing is disabled. The domain logic is unchanged:
 * events are only delivered to this publisher after the database transaction commits.
 */
@Component
@ConditionalOnProperty(name = "lumen.kafka.enabled", havingValue = "false")
public class LoggingCreditEventPublisher implements CreditEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(LoggingCreditEventPublisher.class);

    @Override
    public void publish(CreditEvent event) {
        log.info("Kafka disabled - domain event ready type={} eventId={} reference={}",
                event.eventType(), event.eventId(), event.reference());
    }
}
