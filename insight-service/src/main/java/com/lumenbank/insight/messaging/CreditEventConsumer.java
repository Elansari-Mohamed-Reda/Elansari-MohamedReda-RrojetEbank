package com.lumenbank.insight.messaging;

import com.lumenbank.insight.service.ProjectionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "lumen.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class CreditEventConsumer {

    private static final Logger log = LoggerFactory.getLogger(CreditEventConsumer.class);

    private final ProjectionService projectionService;

    public CreditEventConsumer(ProjectionService projectionService) {
        this.projectionService = projectionService;
    }

    @KafkaListener(topics = "${lumen.kafka.topic}", groupId = "${spring.kafka.consumer.group-id}")
    public void onCreditEvent(ConsumerRecord<String, String> record) {
        log.info("Consumed credit event key={} partition={} offset={}",
                record.key(), record.partition(), record.offset());
        projectionService.apply(record.key(), record.value());
    }
}
