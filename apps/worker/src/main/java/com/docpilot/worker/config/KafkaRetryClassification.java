package com.docpilot.worker.config;

import com.docpilot.ai.analysis.DocumentTooLargeException;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;

/**
 * Failures that retrying cannot fix go to the DLQ after the first attempt. The error handler looks through the
 * cause chain, so the consumer's wrapping exception does not hide them.
 */
@Configuration
public class KafkaRetryClassification {

    public KafkaRetryClassification(DefaultErrorHandler kafkaErrorHandler) {
        kafkaErrorHandler.addNotRetryableExceptions(DocumentTooLargeException.class);
    }
}
