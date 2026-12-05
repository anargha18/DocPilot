package com.docpilot.api.ratelimit;

import java.time.Duration;

/** Counts requests per key in fixed windows, shared by all API instances. */
public interface RateLimiter {

    /** Counts one request for {@code key} and says whether it is within {@code limit} per {@code window}. */
    RateLimitDecision tryAcquire(String key, int limit, Duration window);

    record RateLimitDecision(boolean allowed, long remaining, Duration retryAfter) {

        public static RateLimitDecision allow(long remaining) {
            return new RateLimitDecision(true, remaining, Duration.ZERO);
        }

        public static RateLimitDecision deny(Duration retryAfter) {
            return new RateLimitDecision(false, 0, retryAfter);
        }

        /** Whole seconds for the {@code Retry-After} header (at least 1). */
        public long retryAfterSeconds() {
            return Math.max(1, (retryAfter.toMillis() + 999) / 1000);
        }
    }
}
