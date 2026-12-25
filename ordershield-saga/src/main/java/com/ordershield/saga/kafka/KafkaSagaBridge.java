package com.ordershield.saga.kafka;

import com.ordershield.saga.domain.SagaEventRecord;
import com.ordershield.saga.outbox.SagaEventDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Optional Kafka broker bridge activated with profile "kafka" and app.saga.broker=kafka.
 * Local setup: docker compose --profile kafka up -d
 */
@Component
@Profile("kafka")
@ConditionalOnProperty(name = "app.saga.broker", havingValue = "kafka")
public class KafkaSagaBridge implements SagaEventDispatcher {

    private static final Logger log = LoggerFactory.getLogger(KafkaSagaBridge.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final JsonMapper jsonMapper;
    private final String topic;

    public KafkaSagaBridge(
            KafkaTemplate<String, String> kafkaTemplate,
            JsonMapper jsonMapper,
            @Value("${app.saga.kafka.topic:ordershield.saga.events}") String topic) {
        this.kafkaTemplate = kafkaTemplate;
        this.jsonMapper = jsonMapper;
        this.topic = topic;
    }

    @Override
    public void dispatch(SagaEventRecord event) {
        String payload = jsonMapper.writeValueAsString(event);
        kafkaTemplate.send(topic, event.orderId(), payload);
        log.info("Published saga event {} to Kafka topic {}", event.eventId(), topic);
    }

    @KafkaListener(
            topics = "${app.saga.kafka.topic:ordershield.saga.events}",
            groupId = "${app.saga.kafka.group-id:ordershield-saga-consumer}"
    )
    public void consume(String message) {
        log.info("Consumed Kafka saga event payload ({} bytes)", message.length());
    }
}
