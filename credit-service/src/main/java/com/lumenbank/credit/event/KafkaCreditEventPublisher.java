package com.lumenbank.credit.event;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * Publishes committed domain events to Kafka, using the request reference as the record key
 * so all events of one credit request land in the same partition and stay ordered.
 */
@Component
@ConditionalOnProperty(name = "lumen.kafka.enabled", havingValue = "true", matchIfMissing = true)
public class KafkaCreditEventPublisher implements CreditEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaCreditEventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public KafkaCreditEventPublisher(KafkaTemplate<String, String> kafkaTemplate,
                                     ObjectMapper objectMapper,
                                     @Value("${lumen.kafka.topic}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.topic = topic;
    }

    @Override
    public void publish(CreditEvent event) {
        try {
            String payload = objectMapper.writeValueAsString(event);
            SendResult<String, String> result = kafkaTemplate
                    .send(topic, event.reference(), payload)
                    .get(8, TimeUnit.SECONDS);
            log.info("Kafka event published type={} eventId={} key={} partition={} offset={}",
                    event.eventType(), event.eventId(), event.reference(),
                    result.getRecordMetadata().partition(), result.getRecordMetadata().offset());
        } catch (JsonProcessingException e) {
            log.error("Could not serialize credit event eventId={}", event.eventId(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Interrupted while publishing credit event eventId={}", event.eventId());
        } catch (Exception e) {
            log.error("Kafka publish failed for eventId={} reference={}: {}",
                    event.eventId(), event.reference(), e.getMessage());
        }
    }
}
