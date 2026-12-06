package com.docpilot.api.ratelimit;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Request limits ({@code docpilot.rate-limit.*}, F-11). Keys: client IP for the public auth endpoints, the account
 * email for login attempts, the user id for everything else.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "docpilot.rate-limit")
public class RateLimitProperties {

    private boolean enabled = true;
    /** Public auth endpoints (login, register, refresh, logout) per client IP. */
    private Rule auth = new Rule(20, Duration.ofMinutes(1));
    /** Login attempts per account email, against password guessing from many IPs. */
    private Rule login = new Rule(10, Duration.ofMinutes(15));
    /** Document uploads per user. */
    private Rule upload = new Rule(30, Duration.ofHours(1));
    /** Generation requests (new drafts and retries; each one costs an LLM call) per user. */
    private Rule generation = new Rule(60, Duration.ofHours(1));
    /** All authenticated API calls per user. */
    private Rule api = new Rule(300, Duration.ofMinutes(1));

    @Getter
    @Setter
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Rule {
        private int limit;
        private Duration window;
    }
}
