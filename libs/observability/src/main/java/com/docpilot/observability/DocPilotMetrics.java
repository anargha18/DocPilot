package com.docpilot.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
/**
 * Counters and gauges that are not tied to a single call: retries, dead-lettered messages, consumer lag.
 * Stage and external-call latency come from {@link PipelineObservations}.
 */
@Service
public class DocPilotMetrics {

    public static final String METRIC_RETRIES_TOTAL = "docpilot.retries.total";
    public static final String METRIC_DLQ_MESSAGES_TOTAL = "docpilot.dlq.messages.total";
    public static final String METRIC_KAFKA_CONSUMER_LAG = "docpilot.kafka.consumer.lag";

    private final MeterRegistry meterRegistry;
    private final ConcurrentMap<String, AtomicLong> lagGauges = new ConcurrentHashMap<>();

    public DocPilotMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    public MeterRegistry getMeterRegistry() {
        return meterRegistry;
    }

    public void recordRetry(String component, String operation) {
        Counter.builder(METRIC_RETRIES_TOTAL)
                .description("Total retry attempts across components and operations")
                .tag("component", component != null ? component : "unknown")
                .tag("operation", operation != null ? operation : "unknown")
                .register(meterRegistry)
                .increment();
    }

    public void recordDlqMessage(String topic, String dlqTopic) {
        Counter.builder(METRIC_DLQ_MESSAGES_TOTAL)
                .description("Total messages routed to dead letter queues")
                .tag("topic", topic != null ? topic : "unknown")
                .tag("dlq_topic", dlqTopic != null ? dlqTopic : "unknown")
                .register(meterRegistry)
                .increment();
    }

    public void updateConsumerLag(String group, String topic, long lag) {
        String key = group + "::" + topic;
        AtomicLong value = lagGauges.computeIfAbsent(key, k -> {
            AtomicLong gaugeVal = new AtomicLong(0);
            Gauge.builder(METRIC_KAFKA_CONSUMER_LAG, gaugeVal, AtomicLong::get)
                    .description("Kafka consumer lag per consumer group and topic")
                    .tag("group", group != null ? group : "unknown")
                    .tag("topic", topic != null ? topic : "unknown")
                    .register(meterRegistry);
            return gaugeVal;
        });
        value.set(Math.max(0, lag));
    }
}
