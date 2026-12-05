package com.docpilot.worker.support;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;

/**
 * Kafka seals a record's headers once it is sent, and Spring Kafka's producer observation adds trace headers to every
 * record. Tests that deliver "the same message" twice must therefore send a fresh copy each time.
 */
public final class KafkaTestRecords {

    private KafkaTestRecords() {
    }

    public static <K, V> ProducerRecord<K, V> copyOf(ProducerRecord<K, V> record) {
        ProducerRecord<K, V> copy = new ProducerRecord<>(record.topic(), record.partition(), record.key(), record.value());
        for (Header header : record.headers()) {
            if (!"traceparent".equals(header.key())) {
                copy.headers().add(header.key(), header.value());
            }
        }
        return copy;
    }
}
