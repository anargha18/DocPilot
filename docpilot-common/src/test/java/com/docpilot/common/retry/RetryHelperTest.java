package com.docpilot.common.retry;

import com.docpilot.common.observability.DocPilotMetrics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(MockitoExtension.class)
class RetryHelperTest {

    @Mock
    private ObjectProvider<DocPilotMetrics> metricsProvider;

    private RetryHelper retryHelper;

    @BeforeEach
    void setUp() {
        retryHelper = new RetryHelper(3, 10, 1.5, 50, metricsProvider);
    }

    @Test
    @DisplayName("Succeeds on the first attempt without retrying")
    void firstAttemptSuccess() {
        AtomicInteger attempts = new AtomicInteger();
        String result = retryHelper.execute("op", () -> {
            attempts.incrementAndGet();
            return "success";
        });
        assertThat(result).isEqualTo("success");
        assertThat(attempts.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("Retries a transient failure and returns the eventual result")
    void retriesThenSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        String result = retryHelper.execute("op", () -> {
            if (attempts.incrementAndGet() < 2) {
                throw new RuntimeException("Transient network hiccup");
            }
            return "recovered";
        });
        assertThat(result).isEqualTo("recovered");
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    @DisplayName("After max attempts, rethrows the last exception unchanged")
    void exhaustsAndRethrowsLastException() {
        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> retryHelper.execute("op", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("Persistent failure");
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Persistent failure");
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(retryHelper.getMaxAttempts()).isEqualTo(3);
    }
}
