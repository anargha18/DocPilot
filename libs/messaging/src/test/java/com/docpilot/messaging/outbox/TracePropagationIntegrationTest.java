package com.docpilot.messaging.outbox;

import com.docpilot.observability.TraceContext;
import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F-17: the trace survives the outbox hop. The writer stores the current span's traceparent; the relay (another
 * thread, much later) publishes inside a span of the same trace, which is what Spring Kafka propagates to consumers.
 */
class TracePropagationIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private Tracer tracer;

    @Autowired
    private OutboxWriter outboxWriter;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private TraceContext traceContext;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("The outbox row stores the request's trace and the relay publishes in the same trace")
    @SuppressWarnings("unchecked")
    void traceContinuesAcrossTheOutbox() {
        String aggregateId = UUID.randomUUID().toString();
        Span requestSpan = tracer.nextSpan().name("http request").start();
        UUID eventId;
        try (Tracer.SpanInScope ignored = tracer.withSpan(requestSpan)) {
            eventId = new TransactionTemplate(transactionManager).execute(status ->
                    outboxWriter.append("DOCUMENT", aggregateId, "trace.test", id -> Map.of("eventId", id), "corr-1"));
        } finally {
            requestSpan.end();
        }
        String traceId = requestSpan.context().traceId();

        OutboxEvent row = outboxEventRepository.findById(eventId).orElseThrow();
        assertThat(row.getTraceParent()).startsWith("00-" + traceId + "-");

        // Relay on a thread with no active span: the publish span must belong to the stored trace
        AtomicReference<String> traceIdDuringSend = new AtomicReference<>();
        KafkaTemplate<Object, Object> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
            traceIdDuringSend.set(tracer.currentSpan().context().traceId());
            return CompletableFuture.completedFuture(mock(SendResult.class));
        });
        OutboxRelay relay = new OutboxRelay(outboxEventRepository, kafka, transactionManager, traceContext,
                50, Duration.ofSeconds(5), Duration.ofDays(7));
        assertThat(tracer.currentSpan()).isNull();

        relay.publishPendingEvents();

        assertThat(traceIdDuringSend.get()).isEqualTo(traceId);
        assertThat(outboxEventRepository.findById(eventId).orElseThrow().isPublished()).isTrue();
    }
}
