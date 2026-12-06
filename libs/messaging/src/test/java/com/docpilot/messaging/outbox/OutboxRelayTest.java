package com.docpilot.messaging.outbox;

import com.docpilot.persistence.testsupport.NoOpTransactionManager;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;

    @Mock
    private KafkaTemplate<Object, Object> kafkaTemplate;

    private OutboxRelay outboxRelay;

    @BeforeEach
    void setUp() {
        outboxRelay = new OutboxRelay(outboxEventRepository, kafkaTemplate, new NoOpTransactionManager(), noTracing(),
                50, Duration.ofSeconds(2), Duration.ofDays(7));
    }

    private static OutboxEvent event(String aggregateId, Instant createdAt) {
        return OutboxEvent.builder()
                .aggregateType("DOCUMENT")
                .aggregateId(aggregateId)
                .eventType("document.uploaded")
                .payload("{\"doc\":\"" + aggregateId + "\"}")
                .correlationId("corr-" + aggregateId)
                .createdAt(createdAt)
                .build();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static CompletableFuture failed(String message) {
        return CompletableFuture.failedFuture(new RuntimeException(message));
    }

    @Test
    @DisplayName("No pending rows: nothing is sent")
    void emptyBatch() {
        when(outboxEventRepository.lockPendingBatch(Limit.of(50))).thenReturn(List.of());

        assertThat(outboxRelay.publishPendingEvents()).isZero();
        verify(kafkaTemplate, never()).send(any(ProducerRecord.class));
    }

    @Test
    @DisplayName("Published rows are marked with published_at; headers carry event id and schema version")
    @SuppressWarnings({"unchecked", "rawtypes"})
    void publishesAndMarks() {
        OutboxEvent e = event("doc-1", Instant.now());
        when(outboxEventRepository.lockPendingBatch(Limit.of(50))).thenReturn(List.of(e));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        assertThat(outboxRelay.publishPendingEvents()).isEqualTo(1);
        assertThat(e.isPublished()).isTrue();
        assertThat(e.getPublishedAt()).isCloseTo(Instant.now(), within(Duration.ofSeconds(5)));

        ArgumentCaptor<ProducerRecord> captor = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        ProducerRecord<?, ?> record = captor.getValue();
        assertThat(record.topic()).isEqualTo("document.uploaded");
        assertThat(record.key()).isEqualTo("doc-1");
        assertThat(new String(record.headers().lastHeader("X-Event-Id").value(), StandardCharsets.UTF_8))
                .isEqualTo(e.getId().toString());
        assertThat(new String(record.headers().lastHeader("X-Schema-Version").value(), StandardCharsets.UTF_8))
                .isEqualTo(OutboxRelay.SCHEMA_VERSION);
    }

    @Test
    @DisplayName("A failed send leaves the row unpublished and records the attempt and error")
    @SuppressWarnings("unchecked")
    void failureIsRecorded() {
        OutboxEvent e = event("doc-2", Instant.now());
        when(outboxEventRepository.lockPendingBatch(Limit.of(50))).thenReturn(List.of(e));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(failed("broker unreachable"));

        assertThat(outboxRelay.publishPendingEvents()).isZero();
        assertThat(e.isPublished()).isFalse();
        assertThat(e.getAttempts()).isEqualTo(1);
        assertThat(e.getLastError()).contains("broker unreachable");
    }

    @Test
    @DisplayName("Per-aggregate ordering: after a failure, later events of the same aggregate stay unpublished")
    @SuppressWarnings("unchecked")
    void keepsPerAggregateOrdering() {
        Instant t = Instant.now();
        OutboxEvent first = event("doc-A", t);
        OutboxEvent second = event("doc-A", t.plusMillis(1));
        OutboxEvent other = event("doc-B", t.plusMillis(2));
        when(outboxEventRepository.lockPendingBatch(Limit.of(50))).thenReturn(List.of(first, second, other));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(failed("transient"))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.completedFuture(null));

        assertThat(outboxRelay.publishPendingEvents()).isEqualTo(1);
        assertThat(first.isPublished()).isFalse();
        assertThat(second.isPublished()).as("must wait for the earlier event of doc-A").isFalse();
        assertThat(other.isPublished()).as("a different aggregate is unaffected").isTrue();
    }

    @Test
    @DisplayName("Retention cleanup deletes published rows older than the retention period")
    void purgesOldPublishedRows() {
        when(outboxEventRepository.deletePublishedBefore(any(Instant.class))).thenReturn(3);

        assertThat(outboxRelay.purgePublished()).isEqualTo(3);

        ArgumentCaptor<Instant> cutoff = ArgumentCaptor.forClass(Instant.class);
        verify(outboxEventRepository).deletePublishedBefore(cutoff.capture());
        assertThat(cutoff.getValue()).isCloseTo(Instant.now().minus(Duration.ofDays(7)), within(Duration.ofSeconds(5)));
    }

    @Test
    @DisplayName("If send() itself fails (broker unavailable), the rest of the batch is deferred, not attempted")
    @SuppressWarnings("unchecked")
    void stopsBatchWhenKafkaUnavailable() {
        Instant t = Instant.now();
        OutboxEvent first = event("doc-X", t);
        OutboxEvent second = event("doc-Y", t.plusMillis(1));
        when(outboxEventRepository.lockPendingBatch(Limit.of(50))).thenReturn(List.of(first, second));
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenThrow(new org.apache.kafka.common.errors.TimeoutException("metadata not available"));

        assertThat(outboxRelay.publishPendingEvents()).isZero();
        verify(kafkaTemplate, org.mockito.Mockito.times(1)).send(any(ProducerRecord.class));
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(second.getAttempts()).as("never attempted, so not counted").isZero();
        assertThat(second.isPublished()).isFalse();
    }

    private static com.docpilot.observability.TraceContext noTracing() {
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        return new com.docpilot.observability.TraceContext(
                beans.getBeanProvider(io.micrometer.tracing.Tracer.class),
                beans.getBeanProvider(io.micrometer.tracing.propagation.Propagator.class));
    }
}
