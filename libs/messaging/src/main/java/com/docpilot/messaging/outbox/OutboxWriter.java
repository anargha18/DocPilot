package com.docpilot.messaging.outbox;

import com.docpilot.observability.TraceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.function.Function;

/**
 * Appends events to the transactional outbox. {@link Propagation#MANDATORY} makes it impossible to write an event
 * outside the business transaction that produced it, which is the whole point of the outbox pattern.
 * The generated event id is used for the outbox row id, the payload's {@code eventId} and the
 * {@code X-Event-Id} Kafka header (finding F-12). The current trace is stored with the row so the relay can continue
 * it when it publishes later on another thread (finding F-17).
 */
@Component
@RequiredArgsConstructor
public class OutboxWriter {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final TraceContext traceContext;

    /**
     * @param payloadFactory builds the event payload from the event id
     * @return the event id
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String aggregateType, String aggregateId, String topic,
                       Function<UUID, Object> payloadFactory, String correlationId) {
        UUID eventId = UUID.randomUUID();
        String payload = objectMapper.writeValueAsString(payloadFactory.apply(eventId));
        outboxEventRepository.save(OutboxEvent.builder()
                .id(eventId)
                .aggregateType(aggregateType)
                .aggregateId(aggregateId)
                .eventType(topic)
                .payload(payload)
                .correlationId(correlationId)
                .traceParent(traceContext.currentTraceParent())
                .build());
        return eventId;
    }
}
