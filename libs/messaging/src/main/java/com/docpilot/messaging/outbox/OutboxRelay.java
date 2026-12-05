package com.docpilot.messaging.outbox;

import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.TraceContext;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Limit;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Publishes outbox rows to Kafka (finding F-08).
 * <ul>
 *   <li>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, so any number of API/worker instances can relay
 *       concurrently without double-publishing.</li>
 *   <li>The batch is sent asynchronously and awaited once, instead of one blocking send per row.</li>
 *   <li>Per-aggregate ordering: once an event of an aggregate fails, later events of the same aggregate in the batch
 *       stay unpublished and are retried after it (consumers are idempotent, so a re-send is harmless).</li>
 *   <li>Published rows are deleted after a retention period.</li>
 *   <li>Tracing: each send runs in a span whose parent is the trace stored with the row, so the consumer's span
 *       continues the trace of the request that produced the event (Spring Kafka observation injects the headers).</li>
 * </ul>
 * Transactions are started explicitly with {@link TransactionTemplate}: the scheduled methods call the work
 * methods on {@code this}, which would bypass a {@code @Transactional} proxy (the self-invocation trap, F-01).
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "docpilot.outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    public static final String SCHEMA_VERSION = "1";

    private final OutboxEventRepository outboxEventRepository;
    private final KafkaTemplate<Object, Object> kafkaTemplate;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Duration retention;
    private final TransactionTemplate transactionTemplate;
    private final TraceContext traceContext;

    public OutboxRelay(OutboxEventRepository outboxEventRepository,
                       KafkaTemplate<Object, Object> kafkaTemplate,
                       PlatformTransactionManager transactionManager,
                       TraceContext traceContext,
                       @Value("${docpilot.outbox.relay.batch-size:50}") int batchSize,
                       @Value("${docpilot.outbox.relay.send-timeout:10s}") Duration sendTimeout,
                       @Value("${docpilot.outbox.retention:P7D}") Duration retention) {
        this.outboxEventRepository = outboxEventRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.traceContext = traceContext;
    }

    @Scheduled(
            fixedDelayString = "${docpilot.outbox.relay.fixed-delay-ms:1000}",
            initialDelayString = "${docpilot.outbox.relay.initial-delay-ms:1000}"
    )
    public void scheduledRelay() {
        publishPendingEvents();
    }

    /** Claims and publishes one batch in its own transaction. Safe to call from anywhere. */
    public int publishPendingEvents() {
        Integer published = transactionTemplate.execute(status -> publishBatch());
        return published != null ? published : 0;
    }

    private int publishBatch() {
        List<OutboxEvent> batch = outboxEventRepository.lockPendingBatch(Limit.of(batchSize));
        if (batch.isEmpty()) {
            return 0;
        }

        Map<OutboxEvent, CompletableFuture<SendResult<Object, Object>>> inFlight = new LinkedHashMap<>();
        for (OutboxEvent event : batch) {
            try (var ignored = CorrelationContext.open(event.getCorrelationId())) {
                inFlight.put(event, traceContext.continueTrace(event.getTraceParent(),
                        "outbox publish " + event.getEventType(), () -> kafkaTemplate.send(toRecord(event))));
            } catch (RuntimeException e) {
                // send() itself failed (e.g. broker metadata unavailable after max.block.ms). The remaining rows would
                // block the same way while we hold their locks, so stop here; they stay pending for the next cycle.
                inFlight.put(event, CompletableFuture.failedFuture(e));
                log.warn("Kafka unavailable ({}); deferring {} remaining outbox events to the next cycle",
                        e.getMessage(), batch.size() - inFlight.size());
                break;
            }
        }

        long deadline = System.nanoTime() + sendTimeout.toNanos();
        Set<String> failedAggregates = new HashSet<>();
        Instant now = Instant.now();
        int published = 0;
        for (Map.Entry<OutboxEvent, CompletableFuture<SendResult<Object, Object>>> entry : inFlight.entrySet()) {
            OutboxEvent event = entry.getKey();
            String aggregate = event.getAggregateType() + ":" + event.getAggregateId();
            try {
                long remaining = Math.max(0, deadline - System.nanoTime());
                entry.getValue().get(remaining, TimeUnit.NANOSECONDS);
                if (failedAggregates.contains(aggregate)) {
                    continue; // keep ordering: an earlier event of this aggregate failed
                }
                event.markPublished(now);
                published++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failedAggregates.add(aggregate);
                event.recordFailedAttempt("interrupted");
            } catch (Exception e) {
                failedAggregates.add(aggregate);
                String reason = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                event.recordFailedAttempt(reason);
                log.warn("Outbox event [{}] to topic [{}] not published (attempt {}): {}",
                        event.getId(), event.getEventType(), event.getAttempts(), reason);
            }
        }

        if (published > 0) {
            log.info("Outbox relay published {}/{} events", published, batch.size());
        }
        return published;
    }

    /** Deletes published rows older than the retention period. */
    @Scheduled(fixedDelayString = "${docpilot.outbox.cleanup.fixed-delay-ms:3600000}",
            initialDelayString = "${docpilot.outbox.cleanup.initial-delay-ms:60000}")
    public int purgePublished() {
        Integer result = transactionTemplate.execute(status ->
                outboxEventRepository.deletePublishedBefore(Instant.now().minus(retention)));
        int deleted = result != null ? result : 0;
        if (deleted > 0) {
            log.info("Purged {} published outbox events older than {}", deleted, retention);
        }
        return deleted;
    }

    private ProducerRecord<Object, Object> toRecord(OutboxEvent event) {
        ProducerRecord<Object, Object> record =
                new ProducerRecord<>(event.getEventType(), event.getAggregateId(), event.getPayload());
        header(record, "X-Event-Id", event.getId().toString());
        header(record, "X-Aggregate-Id", event.getAggregateId());
        header(record, "X-Aggregate-Type", event.getAggregateType());
        header(record, "X-Event-Type", event.getEventType());
        header(record, "X-Schema-Version", SCHEMA_VERSION);
        header(record, "X-Correlation-Id", event.getCorrelationId());
        if (!traceContext.isTracing()) {
            // No tracer: forward the stored context as-is (with a tracer, Spring Kafka injects the current span's)
            header(record, TraceContext.TRACEPARENT, event.getTraceParent());
        }
        return record;
    }

    private static void header(ProducerRecord<Object, Object> record, String name, String value) {
        if (value != null) {
            record.headers().add(new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
