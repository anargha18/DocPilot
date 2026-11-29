package com.docpilot.common.retry;

import com.docpilot.common.observability.DocPilotMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.retry.RetryException;
import org.springframework.core.retry.RetryListener;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.core.retry.Retryable;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * In-process retry with exponential backoff, built on Spring Framework 7 core retry.
 *
 * <p>Retry policy (finding F-09): only one layer may retry a given call.
 * <ul>
 *   <li>Kafka consumers do <b>not</b> use this helper; the Kafka error handler retries the whole record and then
 *       routes it to the DLQ.</li>
 *   <li>Object storage relies on the AWS SDK's own retry strategy.</li>
 *   <li>This helper is for synchronous request paths with no outer retry (e.g. AI generation in the API).</li>
 * </ul>
 */
@Slf4j
@Component
public class RetryHelper {

    private final RetryTemplate retryTemplate;
    private final long maxAttempts;

    public RetryHelper(
            @Value("${docpilot.retry.max-attempts:3}") long maxAttempts,
            @Value("${docpilot.retry.initial-interval-ms:1000}") long initialIntervalMs,
            @Value("${docpilot.retry.multiplier:2.0}") double multiplier,
            @Value("${docpilot.retry.max-interval-ms:10000}") long maxIntervalMs,
            ObjectProvider<DocPilotMetrics> metricsProvider
    ) {
        this.maxAttempts = Math.max(1, maxAttempts);
        RetryPolicy policy = RetryPolicy.builder()
                .maxRetries(this.maxAttempts - 1)
                .delay(Duration.ofMillis(initialIntervalMs))
                .multiplier(multiplier)
                .maxDelay(Duration.ofMillis(maxIntervalMs))
                .build();
        this.retryTemplate = new RetryTemplate(policy);
        this.retryTemplate.setRetryListener(new RetryListener() {
            @Override
            public void beforeRetry(RetryPolicy retryPolicy, Retryable<?> retryable) {
                log.warn("Call [{}] failed; retrying with backoff", retryable.getName());
                metricsProvider.ifAvailable(m -> m.recordRetry("external_call", retryable.getName()));
            }
        });
    }

    /**
     * Runs the call, retrying on any exception. When all attempts fail, the last exception is rethrown
     * unchanged if it is unchecked, otherwise wrapped in an {@link IllegalStateException}.
     */
    public <T> T execute(String name, Supplier<T> call) {
        try {
            return retryTemplate.execute(new Retryable<T>() {
                @Override
                public T execute() {
                    return call.get();
                }

                @Override
                public String getName() {
                    return name;
                }
            });
        } catch (RetryException e) {
            Throwable last = e.getLastException() != null ? e.getLastException() : e;
            if (last instanceof RuntimeException re) {
                throw re;
            }
            throw new IllegalStateException("Call [" + name + "] failed after " + maxAttempts + " attempts", last);
        }
    }

    public long getMaxAttempts() {
        return maxAttempts;
    }
}
