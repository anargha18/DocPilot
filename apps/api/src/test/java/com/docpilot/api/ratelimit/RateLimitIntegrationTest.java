package com.docpilot.api.ratelimit;

import com.docpilot.api.testsupport.TestUsers;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.persistence.UserRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F-11: request limits are enforced across instances through Redis (real Redis container). */
@SpringBootTest(properties = {
        "docpilot.rate-limit.enabled=true",
        "docpilot.rate-limit.auth.limit=6",
        "docpilot.rate-limit.auth.window=PT1M",
        "docpilot.rate-limit.login.limit=3",
        "docpilot.rate-limit.login.window=PT15M",
        "docpilot.rate-limit.api.limit=4",
        "docpilot.rate-limit.api.window=PT1M"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
@Testcontainers
class RateLimitIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private RedisRateLimiter rateLimiter;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private UserRepository userRepository;

    @Test
    @DisplayName("Limiter: counts per key in a fixed window that expires; keys are independent")
    void limiterCountsPerKeyAndWindow() {
        String key = "test:" + UUID.randomUUID();
        Duration window = Duration.ofSeconds(2);
        assertThat(rateLimiter.tryAcquire(key, 2, window).remaining()).isEqualTo(1);
        assertThat(rateLimiter.tryAcquire(key, 2, window).allowed()).isTrue();
        RateLimiter.RateLimitDecision denied = rateLimiter.tryAcquire(key, 2, window);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfterSeconds()).isBetween(1L, 2L);
        assertThat(redis.getExpire("rate_limit:" + key)).as("every key expires").isPositive();
        assertThat(rateLimiter.tryAcquire("test:" + UUID.randomUUID(), 2, window).allowed()).isTrue();

        await().atMost(Duration.ofSeconds(5)).until(() -> rateLimiter.tryAcquire(key, 2, window).allowed());
    }

    @Test
    @DisplayName("Login attempts are limited per account (429 with Retry-After), even from different addresses")
    void loginAttemptsPerAccount() throws Exception {
        String email = "victim-" + UUID.randomUUID() + "@docpilot.test";
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/auth/login").with(fromIp("10.1.0." + i))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"" + email + "\",\"password\":\"guess-number-" + i + "\"}"))
                    .andExpect(status().isUnauthorized());
        }
        mockMvc.perform(post("/api/v1/auth/login").with(fromIp("10.1.0.99"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email.toUpperCase() + "\",\"password\":\"another-guess\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.status").value(429));
    }

    @Test
    @DisplayName("Public auth endpoints are limited per client IP; the request never reaches the controller")
    void authEndpointsPerIp() throws Exception {
        RequestPostProcessor ip = fromIp("10.2.0." + (int) (Math.random() * 200));
        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/v1/auth/register").with(ip).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/v1/auth/register").with(ip).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        mockMvc.perform(post("/api/v1/auth/register").with(fromIp("10.3.0.1")).contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Authenticated calls are limited per user; other users are unaffected")
    void apiCallsPerUser() throws Exception {
        User busy = TestUsers.create(userRepository, "busy-" + UUID.randomUUID() + "@docpilot.test", UserRole.USER);
        User calm = TestUsers.create(userRepository, "calm-" + UUID.randomUUID() + "@docpilot.test", UserRole.USER);
        for (int i = 0; i < 4; i++) {
            mockMvc.perform(get("/api/v1/documents").with(TestUsers.as(busy))).andExpect(status().isOk());
        }
        mockMvc.perform(get("/api/v1/documents").with(TestUsers.as(busy)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));
        mockMvc.perform(get("/api/v1/documents").with(TestUsers.as(calm))).andExpect(status().isOk());
    }

    private static RequestPostProcessor fromIp(String address) {
        return request -> {
            request.setRemoteAddr(address);
            return request;
        };
    }
}
