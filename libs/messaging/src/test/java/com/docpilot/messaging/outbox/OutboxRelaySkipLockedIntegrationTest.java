package com.docpilot.messaging.outbox;

import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * F-08 regression on real Postgres: two relay instances running at the same time must never publish the same
 * outbox row twice. Rows are claimed with {@code SELECT ... FOR UPDATE SKIP LOCKED}.
 */
class OutboxRelaySkipLockedIntegrationTest extends PostgresIntegrationTest {

    private static final int EVENTS = 20;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private final Map<String, AtomicInteger> sendsPerEvent = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        for (int i = 0; i < EVENTS; i++) {
            outboxEventRepository.save(OutboxEvent.builder()
                    .aggregateType("DOCUMENT")
                    .aggregateId("doc-" + i)
                    .eventType("document.uploaded")
                    .payload("{\"n\":" + i + "}")
                    .build());
        }
    }

    @SuppressWarnings("unchecked")
    private KafkaTemplate<Object, Object> slowCountingKafka() {
        KafkaTemplate<Object, Object> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
            ProducerRecord<Object, Object> record = invocation.getArgument(0);
            String eventId = new String(record.headers().lastHeader("X-Event-Id").value(), StandardCharsets.UTF_8);
            sendsPerEvent.computeIfAbsent(eventId, k -> new AtomicInteger()).incrementAndGet();
            Thread.sleep(20); // keep the row locks held while the other relay runs
            return CompletableFuture.completedFuture(null);
        });
        return kafka;
    }

    @Test
    @DisplayName("Two concurrent relays publish every event exactly once")
    void concurrentRelaysNeverDoublePublish() throws Exception {
        OutboxRelay relayA = newRelay();
        OutboxRelay relayB = newRelay();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Integer>> results = List.of(
                    pool.submit(() -> drain(relayA, start)),
                    pool.submit(() -> drain(relayB, start)));
            start.countDown();
            int total = 0;
            for (Future<Integer> result : results) {
                total += result.get(60, TimeUnit.SECONDS);
            }

            assertThat(total).isEqualTo(EVENTS);
            assertThat(sendsPerEvent).hasSize(EVENTS);
            assertThat(sendsPerEvent.values()).allMatch(count -> count.get() == 1);
            assertThat(outboxEventRepository.findByPublishedAtIsNullOrderByCreatedAtAsc()).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("The scheduled entry point opens its own transaction (regression: self-invocation bypassed @Transactional)")
    void scheduledRelayRunsWithoutCallerTransaction() {
        OutboxRelay relay = newRelay();

        for (int i = 0; i < EVENTS / 5; i++) {
            relay.scheduledRelay(); // no surrounding transaction, exactly like the @Scheduled thread
        }

        assertThat(outboxEventRepository.findByPublishedAtIsNullOrderByCreatedAtAsc()).isEmpty();
        assertThat(sendsPerEvent).hasSize(EVENTS);
    }

    private OutboxRelay newRelay() {
        return new OutboxRelay(outboxEventRepository, slowCountingKafka(), transactionManager, noTracing(),
                5, Duration.ofSeconds(5), Duration.ofDays(7));
    }

    private static int drain(OutboxRelay relay, CountDownLatch start) throws InterruptedException {
        start.await();
        int published = 0;
        int batch;
        do {
            batch = relay.publishPendingEvents();
            published += batch;
        } while (batch > 0);
        return published;
    }

    private static com.docpilot.observability.TraceContext noTracing() {
        var beans = new org.springframework.beans.factory.support.StaticListableBeanFactory();
        return new com.docpilot.observability.TraceContext(
                beans.getBeanProvider(io.micrometer.tracing.Tracer.class),
                beans.getBeanProvider(io.micrometer.tracing.propagation.Propagator.class));
    }
}
