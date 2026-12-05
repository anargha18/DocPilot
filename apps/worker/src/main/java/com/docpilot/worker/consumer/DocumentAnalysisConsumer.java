package com.docpilot.worker.consumer;

import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.messaging.event.InboundEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.DuplicateEventException;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.service.DocumentAnalysisService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/** {@code document.uploaded} → analysis. Errors are rethrown for the Kafka error handler (retry, then DLQ). */
@Slf4j
@Component
@ConditionalOnProperty(name = "docpilot.analysis-consumer.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class DocumentAnalysisConsumer {

    public static final String CONSUMER_NAME = "document-analysis-consumer";

    private final DocumentAnalysisService documentAnalysisService;
    private final IdempotentConsumerService idempotentConsumerService;
    private final PipelineObservations observations;
    private final ObjectMapper objectMapper;

    @KafkaListener(
            topics = KafkaTopics.DOCUMENT_UPLOADED,
            groupId = "${spring.kafka.consumer.group-id:docpilot-worker-group}",
            containerFactory = "kafkaListenerContainerFactory"
    )
    public void consume(ConsumerRecord<String, String> record) {
        InboundEvent<DocumentUploadedEvent> event = InboundEvent.parse(record, objectMapper, DocumentUploadedEvent.class);
        DocumentUploadedEvent payload = event.payload();
        UUID documentId = payload != null && payload.getDocumentId() != null ? payload.getDocumentId() : event.keyAsUuid();

        try (var ignored = CorrelationContext.open(event.correlationId())) {
            if (idempotentConsumerService.isAlreadyProcessed(event.eventId(), CONSUMER_NAME)) {
                log.info("[IDEMPOTENT SKIP] Event [{}] was already processed by [{}]", event.eventId(), CONSUMER_NAME);
                return;
            }
            if (documentId == null) {
                log.error("Unable to resolve documentId from event [{}]. Skipping processing.", event.eventId());
                return;
            }
            try {
                observations.stage("analysis", documentId, () -> documentAnalysisService.analyze(documentId,
                        event.eventId(), CONSUMER_NAME,
                        payload != null ? payload.getStorageKey() : null,
                        payload != null ? payload.getFilename() : null,
                        event.correlationId()));
            } catch (DuplicateEventException e) {
                log.info("[IDEMPOTENT SKIP] Event [{}] was processed concurrently by [{}]", event.eventId(), CONSUMER_NAME);
            } catch (RuntimeException e) {
                log.error("Analysis failed for document [{}] event [{}]: {}", documentId, event.eventId(), e.getMessage(), e);
                documentAnalysisService.markFailed(documentId, e.getClass().getSimpleName() + ": " + e.getMessage());
                throw new RuntimeException("Document analysis processing failed: " + event.eventId(), e);
            }
        }
    }
}
