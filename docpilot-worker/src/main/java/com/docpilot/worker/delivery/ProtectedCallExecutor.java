package com.docpilot.worker.delivery;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;

/**
 * Runs one external provider call with a time limit inside a circuit breaker.
 * The call is submitted as a {@link java.util.concurrent.Future} so a timeout really cancels (interrupts) it,
 * instead of leaving it running in the background. There is no retry here: the Kafka error handler retries the
 * whole record, and the circuit breaker sees every attempt (finding F-09).
 */
@Component
public class ProtectedCallExecutor {

    private final ExecutorService executor;

    public ProtectedCallExecutor(@Qualifier("deliveryExecutorService") ExecutorService executor) {
        this.executor = executor;
    }

    public <T> T call(CircuitBreaker circuitBreaker, TimeLimiter timeLimiter, Callable<T> call) throws Exception {
        Callable<T> timed = TimeLimiter.decorateFutureSupplier(timeLimiter, () -> executor.submit(call));
        return circuitBreaker.executeCallable(timed);
    }
}
