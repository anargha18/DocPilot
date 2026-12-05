package com.docpilot.messaging.idempotency;

import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class ProcessedEventRepositoryTest extends PostgresIntegrationTest {

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Test
    @DisplayName("insertIfAbsent records an event once per consumer and reports duplicates without failing")
    void shouldInsertOncePerConsumer() {
        String eventId = UUID.randomUUID().toString();

        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId, "consumer-a")).isFalse();
        assertThat(processedEventRepository.insertIfAbsent("consumer-a", eventId, Instant.now())).isEqualTo(1);
        assertThat(processedEventRepository.insertIfAbsent("consumer-a", eventId, Instant.now())).isZero();
        assertThat(processedEventRepository.insertIfAbsent("consumer-b", eventId, Instant.now())).isEqualTo(1);

        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId, "consumer-a")).isTrue();
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId, "consumer-c")).isFalse();
    }

    @Test
    @DisplayName("deleteByEventId forgets an event for every consumer (DLQ replay)")
    void shouldDeleteForAllConsumers() {
        String eventId = UUID.randomUUID().toString();
        processedEventRepository.insertIfAbsent("consumer-a", eventId, Instant.now());
        processedEventRepository.insertIfAbsent("consumer-b", eventId, Instant.now());

        assertThat(processedEventRepository.deleteByEventId(eventId)).isEqualTo(2);
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId, "consumer-a")).isFalse();
    }

    @Test
    @DisplayName("deleteProcessedBefore purges only markers older than the cutoff")
    void shouldPurgeOldMarkers() {
        String oldEvent = UUID.randomUUID().toString();
        String recentEvent = UUID.randomUUID().toString();
        processedEventRepository.insertIfAbsent("consumer-a", oldEvent, Instant.now().minus(40, ChronoUnit.DAYS));
        processedEventRepository.insertIfAbsent("consumer-a", recentEvent, Instant.now());

        processedEventRepository.deleteProcessedBefore(Instant.now().minus(30, ChronoUnit.DAYS));

        assertThat(processedEventRepository.existsByEventIdAndConsumerName(oldEvent, "consumer-a")).isFalse();
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(recentEvent, "consumer-a")).isTrue();
    }
}
