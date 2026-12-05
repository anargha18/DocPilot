package com.docpilot.worker.consumer;

import com.docpilot.messaging.event.CommunicationRequestedEvent;
import com.docpilot.messaging.event.InboundEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.DuplicateEventException;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.service.ContentGenerationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * {@code communication.requested} → LLM generation (finding F-05). Failures are rethrown so the Kafka error handler
 * retries with backoff and then dead-letters the record; the communication shows {@code GENERATION_FAILED} meanwhile.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "docpilot.generation-consumer.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class CommunicationGenerationConsumer {

    public static final String CONSUMER_NAME = "communication-generation-consumer";

    private final ContentGenerationService contentGenerationService;
    private final IdempotentConsumerService idempotentConsumerService;
    private final PipelineObservations observations;
    private final ObjectMapper objectMapper;

    @KafkaListener(
            topics = KafkaTopics.COMMUNICATION_REQUESTED,
            groupId = "${docpilot.kafka.consumer.generation-group-id:docpilot-generation-group}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(ConsumerRecord<String, String> record) {
        InboundEvent<CommunicationRequestedEvent> event =
                InboundEvent.parse(record, objectMapper, CommunicationRequestedEvent.class);
        CommunicationRequestedEvent payload = event.payload();
        UUID communicationId = payload != null && payload.getCommunicationId() != null
                ? payload.getCommunicationId() : event.keyAsUuid();

        try (var ignored = CorrelationContext.open(event.correlationId())) {
            if (communicationId == null) {
                log.error("Unable to resolve communicationId from event [{}]. Skipping.", event.eventId());
                return;
            }
            if (idempotentConsumerService.isAlreadyProcessed(event.eventId(), CONSUMER_NAME)) {
                log.info("[IDEMPOTENT SKIP] Event [{}] was already processed by [{}]", event.eventId(), CONSUMER_NAME);
                return;
            }
            UUID documentId = payload != null ? payload.getDocumentId() : null;
            try {
                observations.stage("generation", documentId,
                        () -> contentGenerationService.generate(communicationId, event.eventId(), CONSUMER_NAME));
            } catch (DuplicateEventException e) {
                log.info("[IDEMPOTENT SKIP] Event [{}] was processed concurrently by [{}]", event.eventId(), CONSUMER_NAME);
            }
        }
    }
}
