package com.docpilot.messaging.event;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * A consumed record with its envelope resolved once (finding F-16: every consumer used to repeat this).
 * Event id: {@code X-Event-Id} header, else the payload's {@code eventId}, else topic-partition-offset.
 * Correlation id: {@code X-Correlation-Id} header, else the payload's, else the record key.
 *
 * @param payload the parsed payload, or null if the value was empty or not valid JSON for {@code T}
 */
public record InboundEvent<T extends DomainEvent>(String eventId, String correlationId, String key, T payload) {

    public static final String EVENT_ID_HEADER = "X-Event-Id";
    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";

    public static <T extends DomainEvent> InboundEvent<T> parse(ConsumerRecord<String, String> record,
                                                               ObjectMapper objectMapper, Class<T> type) {
        T payload = null;
        if (record.value() != null && !record.value().isBlank()) {
            try {
                payload = objectMapper.readValue(record.value(), type);
            } catch (RuntimeException ignored) {
                // Unreadable payload: the consumer decides (usually: log and skip, nothing can fix it by retrying)
            }
        }
        String eventId = firstNonBlank(header(record, EVENT_ID_HEADER),
                payload != null && payload.getEventId() != null ? payload.getEventId().toString() : null,
                record.topic() + "-" + record.partition() + "-" + record.offset());
        String correlationId = firstNonBlank(header(record, CORRELATION_ID_HEADER),
                payload != null ? payload.getCorrelationId() : null,
                record.key() != null ? record.key() : UUID.randomUUID().toString());
        return new InboundEvent<>(eventId, correlationId, record.key(), payload);
    }

    /** The record key as a UUID (aggregate id), or null. */
    public UUID keyAsUuid() {
        try {
            return key != null ? UUID.fromString(key) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String header(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header != null && header.value() != null ? new String(header.value(), StandardCharsets.UTF_8) : null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }
}
