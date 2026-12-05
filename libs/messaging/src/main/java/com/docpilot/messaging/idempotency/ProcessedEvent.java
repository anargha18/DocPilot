package com.docpilot.messaging.idempotency;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.io.Serializable;
import java.time.Instant;

/**
 * Marks an event as handled by one consumer. Rows are inserted with {@code INSERT ... ON CONFLICT DO NOTHING}
 * (see {@code ProcessedEventRepository#insertIfAbsent}) inside the consumer's business transaction.
 */
@Getter
@Entity
@Immutable
@Table(name = "processed_events")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProcessedEvent {

    @EmbeddedId
    private Key id;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private Instant processedAt;

    public String getConsumerName() {
        return id.consumerName();
    }

    public String getEventId() {
        return id.eventId();
    }

    @Embeddable
    public record Key(
            @Column(name = "consumer_name", nullable = false, length = 100) String consumerName,
            @Column(name = "event_id", nullable = false) String eventId
    ) implements Serializable {
    }
}
