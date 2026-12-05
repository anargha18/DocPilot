package com.docpilot.api.events;

import com.docpilot.messaging.event.DomainEvent;
import com.docpilot.messaging.event.InboundEvent;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.docpilot.messaging.event.KafkaTopics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.UUID;

/**
 * Forwards status events from Kafka to SSE subscribers. Each API instance uses its own consumer group (random
 * suffix) starting at the latest offset, so every instance sees every event and only live changes are streamed.
 * Nothing is retried or dead-lettered: a missed notification only costs the client a refresh.
 * {@code docpilot.sse.kafka.enabled=false} keeps the listener from connecting (tests call {@link #onEvent} directly).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PipelineEventListener {

    /** Fields copied to the client; generated text stays behind the authenticated REST API. */
    private static final List<String> FIELDS = List.of(
            "documentId", "communicationId", "type", "status", "reason", "attempt", "destination", "category");

    private final DocumentEventStream stream;
    private final ObjectMapper objectMapper;

    @KafkaListener(
            topics = {
                    KafkaTopics.DOCUMENT_ANALYZED, KafkaTopics.DOCUMENT_ANALYSIS_FAILED,
                    KafkaTopics.COMMUNICATION_REQUESTED, KafkaTopics.COMMUNICATION_GENERATED,
                    KafkaTopics.COMMUNICATION_GENERATION_FAILED, KafkaTopics.COMMUNICATION_APPROVED,
                    KafkaTopics.COMMUNICATION_DELIVERED, KafkaTopics.COMMUNICATION_FAILED
            },
            groupId = "docpilot-api-sse-${random.uuid}",
            autoStartup = "${docpilot.sse.kafka.enabled:true}",
            properties = "auto.offset.reset=latest"
    )
    public void onEvent(ConsumerRecord<String, String> record) {
        try {
            JsonNode payload = objectMapper.readTree(record.value());
            JsonNode documentId = payload.get("documentId");
            if (documentId == null || documentId.isNull()) {
                return;
            }
            ObjectNode data = objectMapper.createObjectNode();
            data.put("event", record.topic());
            for (String field : FIELDS) {
                JsonNode value = payload.get(field);
                if (value != null && !value.isNull()) {
                    data.set(field, value);
                }
            }
            String eventId = InboundEvent.parse(record, objectMapper, Envelope.class).eventId();
            stream.publish(UUID.fromString(documentId.asString()), record.topic(), eventId, data);
        } catch (RuntimeException e) {
            log.warn("Could not forward event from [{}] to SSE subscribers: {}", record.topic(), e.getMessage());
        }
    }

    /** Minimal payload view for envelope resolution. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Envelope(UUID eventId, UUID documentId, String correlationId)
            implements DomainEvent {
        @Override public UUID getEventId() { return eventId; }
        @Override public UUID getDocumentId() { return documentId; }
        @Override public String getCorrelationId() { return correlationId; }
    }
}
