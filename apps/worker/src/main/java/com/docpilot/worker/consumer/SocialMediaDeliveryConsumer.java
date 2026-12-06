package com.docpilot.worker.consumer;

import com.docpilot.domain.CommunicationType;
import com.docpilot.messaging.event.CommunicationApprovedEvent;
import com.docpilot.messaging.event.InboundEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.delivery.DeliveryOutcome;
import com.docpilot.worker.delivery.DeliveryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * {@code communication.approved} → SOCIAL delivery. Its own consumer group, so a failing provider never blocks the
 * other channel; events of the other type are ignored. A failed send is rethrown (Kafka retry, then DLQ).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "docpilot.social-consumer.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class SocialMediaDeliveryConsumer {

    public static final String CONSUMER_NAME = "social-media-delivery-consumer";
    private static final CommunicationType TYPE = CommunicationType.SOCIAL;

    private final DeliveryService deliveryService;
    private final IdempotentConsumerService idempotentConsumerService;
    private final PipelineObservations observations;
    private final ObjectMapper objectMapper;

    @KafkaListener(
            topics = KafkaTopics.COMMUNICATION_APPROVED,
            groupId = "${docpilot.kafka.consumer.social-group-id:docpilot-social-delivery-group}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(ConsumerRecord<String, String> record) {
        InboundEvent<CommunicationApprovedEvent> event =
                InboundEvent.parse(record, objectMapper, CommunicationApprovedEvent.class);
        CommunicationApprovedEvent payload = event.payload();
        if (payload != null && payload.getType() != null && payload.getType() != TYPE) {
            return;
        }
        UUID communicationId = payload != null && payload.getCommunicationId() != null
                ? payload.getCommunicationId() : event.keyAsUuid();

        try (var ignored = CorrelationContext.open(event.correlationId())) {
            if (communicationId == null) {
                log.warn("Unable to resolve communicationId for event [{}]. Skipping.", event.eventId());
                return;
            }
            if (idempotentConsumerService.isAlreadyProcessed(event.eventId(), CONSUMER_NAME)) {
                log.info("[IDEMPOTENT SKIP] Event [{}] was already processed by [{}]", event.eventId(), CONSUMER_NAME);
                return;
            }
            DeliveryOutcome outcome = observations.stage("delivery", payload != null ? payload.getDocumentId() : null,
                    () -> deliveryService.deliver(TYPE, communicationId, event.eventId(), CONSUMER_NAME));
            if (outcome == DeliveryOutcome.FAILED) {
                // Throwing hands the record to the Kafka error handler: retry with backoff, then DLQ
                throw new RuntimeException(TYPE + " delivery failed for communication: " + communicationId);
            }
        }
    }
}
