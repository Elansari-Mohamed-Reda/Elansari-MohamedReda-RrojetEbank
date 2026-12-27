package com.lumenbank.notification.messaging;

import com.lumenbank.notification.service.NotificationIngestService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "lumen.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class CreditDecisionConsumer {

    private static final Logger log = LoggerFactory.getLogger(CreditDecisionConsumer.class);

    private final NotificationIngestService ingestService;

    public CreditDecisionConsumer(NotificationIngestService ingestService) {
        this.ingestService = ingestService;
    }

    @KafkaListener(topics = "${lumen.kafka.topic}", groupId = "${spring.kafka.consumer.group-id}")
    public void onCreditEvent(ConsumerRecord<String, String> record) {
        log.info("Consumed credit event key={} partition={} offset={}",
                record.key(), record.partition(), record.offset());
        NotificationIngestService.IngestOutcome outcome = ingestService.ingest(record.key(), record.value());
        log.debug("Credit event processing outcome={} key={} offset={}", outcome, record.key(), record.offset());
    }
}
