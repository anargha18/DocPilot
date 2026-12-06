package com.docpilot.api.ratelimit;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisRateLimiterTest {

    @SuppressWarnings("unchecked")
    private final ObjectProvider<StringRedisTemplate> provider = mock(ObjectProvider.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    @Test
    @DisplayName("Fails open when Redis is down, counts the error, and stops asking Redis for a while")
    @SuppressWarnings("unchecked")
    void failsOpenWithBackoff() {
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.execute(any(RedisScript.class), anyList(), anyString()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));
        RedisRateLimiter limiter = new RedisRateLimiter(provider, meters);

        assertThat(limiter.tryAcquire("k", 1, Duration.ofMinutes(1)).allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", 1, Duration.ofMinutes(1)).allowed()).isTrue();
        assertThat(limiter.tryAcquire("k", 1, Duration.ofMinutes(1)).allowed()).isTrue();

        verify(redis, times(1)).execute(any(RedisScript.class), anyList(), anyString());
        assertThat(meters.counter("docpilot.ratelimit.errors").count()).isEqualTo(1);
    }

    @Test
    @DisplayName("Denies above the limit with the remaining window as Retry-After")
    @SuppressWarnings("unchecked")
    void deniesAboveLimit() {
        when(provider.getIfAvailable()).thenReturn(redis);
        when(redis.execute(any(RedisScript.class), anyList(), anyString())).thenReturn(List.of(3L, 41_500L));
        RedisRateLimiter limiter = new RedisRateLimiter(provider, meters);

        RateLimiter.RateLimitDecision decision = limiter.tryAcquire("k", 2, Duration.ofMinutes(1));

        assertThat(decision.allowed()).isFalse();
        assertThat(decision.retryAfterSeconds()).isEqualTo(42);
    }

    @Test
    @DisplayName("Without Redis configured every request is allowed")
    void noRedisAllows() {
        when(provider.getIfAvailable()).thenReturn(null);
        assertThat(new RedisRateLimiter(provider, meters).tryAcquire("k", 1, Duration.ofMinutes(1)).allowed()).isTrue();
    }
}
