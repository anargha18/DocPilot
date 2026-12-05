package com.docpilot.api.ratelimit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-window limiter in Redis, so the limit holds across API instances. The increment and the window expiry run
 * in one Lua script (atomic; the old INCR + EXPIRE pair could leave a key without expiry).
 *
 * <p>Fails open: if Redis is unavailable the request is allowed, the error is counted
 * ({@code docpilot.ratelimit.errors}) and Redis is not asked again for {@link #FAIL_OPEN_BACKOFF}, so an outage
 * does not add a timeout to every request. Availability of the API is preferred over strict limiting.
 */
@Slf4j
@Component
public class RedisRateLimiter implements RateLimiter {

    static final Duration FAIL_OPEN_BACKOFF = Duration.ofSeconds(10);

    private static final RedisScript<List> FIXED_WINDOW = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
              ttl = tonumber(ARGV[1])
            end
            return {count, ttl}
            """, List.class);

    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
    private final Counter errors;
    private final AtomicLong skipRedisUntilMillis = new AtomicLong();

    public RedisRateLimiter(ObjectProvider<StringRedisTemplate> redisTemplateProvider, MeterRegistry meterRegistry) {
        this.redisTemplateProvider = redisTemplateProvider;
        this.errors = Counter.builder("docpilot.ratelimit.errors")
                .description("Rate limiter calls that failed open because Redis was unavailable")
                .register(meterRegistry);
    }

    @Override
    public RateLimitDecision tryAcquire(String key, int limit, Duration window) {
        StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
        if (redis == null || System.currentTimeMillis() < skipRedisUntilMillis.get()) {
            return RateLimitDecision.allow(limit);
        }
        try {
            List<?> result = redis.execute(FIXED_WINDOW, List.of("rate_limit:" + key),
                    String.valueOf(window.toMillis()));
            long count = ((Number) result.get(0)).longValue();
            long ttlMillis = ((Number) result.get(1)).longValue();
            if (count > limit) {
                return RateLimitDecision.deny(Duration.ofMillis(Math.max(ttlMillis, 1)));
            }
            return RateLimitDecision.allow(limit - count);
        } catch (RuntimeException e) {
            errors.increment();
            skipRedisUntilMillis.set(System.currentTimeMillis() + FAIL_OPEN_BACKOFF.toMillis());
            log.warn("Rate limiter unavailable, allowing requests for {} s: {}", FAIL_OPEN_BACKOFF.toSeconds(),
                    e.getMessage());
            return RateLimitDecision.allow(limit);
        }
    }
}
