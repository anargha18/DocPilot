package com.docpilot.api.ratelimit;

import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Behind the web app's nginx and the Kubernetes Gateway the API sees the proxy as the TCP peer. With
 * {@code server.forward-headers-strategy=native} (docker profile) Tomcat's RemoteIpValve takes the client address,
 * scheme and host from {@code X-Forwarded-*}, but only from trusted proxies (private address ranges): the per-IP
 * rate limit then counts real clients, and a same-origin HTTPS request is not mistaken for a cross-origin one.
 * Runs on a real Tomcat (the valve does not take part in MockMvc requests); the test client connects from loopback,
 * which is a trusted proxy.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.forward-headers-strategy=native",
        "docpilot.rate-limit.enabled=true",
        "docpilot.rate-limit.auth.limit=2",
        "docpilot.rate-limit.auth.window=PT1M"})
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
@Testcontainers
class ForwardedHeadersIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8.12.0-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", REDIS::getFirstMappedPort);
    }

    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("The per-IP auth limit counts the forwarded client address, not the proxy")
    void rateLimitUsesForwardedClient() throws Exception {
        assertThat(register("X-Forwarded-For", "203.0.113.10")).isEqualTo(400);
        assertThat(register("X-Forwarded-For", "203.0.113.10")).isEqualTo(400);
        assertThat(register("X-Forwarded-For", "203.0.113.10")).as("third request of the same client").isEqualTo(429);

        assertThat(register("X-Forwarded-For", "203.0.113.11")).as("another client behind the same proxy")
                .isEqualTo(400);
    }

    @Test
    @DisplayName("A client cannot dodge the limit by sending its own X-Forwarded-For entries")
    void spoofedEntriesAreIgnored() throws Exception {
        // The proxy appends the address it saw; the valve walks from the right and stops at the first untrusted one
        assertThat(register("X-Forwarded-For", "198.51.100.1, 203.0.113.20")).isEqualTo(400);
        assertThat(register("X-Forwarded-For", "198.51.100.2, 203.0.113.20")).isEqualTo(400);
        assertThat(register("X-Forwarded-For", "198.51.100.3, 203.0.113.20")).isEqualTo(429);
    }

    @Test
    @DisplayName("Behind TLS termination a same-origin request is same-origin (scheme and host from the proxy)")
    void forwardedSchemeAndHost() throws Exception {
        String origin = "https://docpilot.example";
        assertThat(register("X-Forwarded-For", "203.0.113.30", "Origin", origin,
                "X-Forwarded-Proto", "https", "X-Forwarded-Host", "docpilot.example"))
                .as("reaches validation, not rejected by CORS").isEqualTo(400);
        assertThat(register("X-Forwarded-For", "203.0.113.31", "Origin", origin))
                .as("control: without the forwarded scheme and host the origin is foreign").isEqualTo(403);
    }

    @Test
    @DisplayName("Plain HTTP on a non-default port (Compose :4173, kind port-forward) needs the forwarded port")
    void forwardedSchemeOnNonDefaultPort() throws Exception {
        // The valve resets the port to the scheme's default once X-Forwarded-Proto is present; the web app's nginx
        // therefore forwards the port from the browser's Host header (web/nginx/default.conf.template)
        String origin = "http://localhost:" + port;
        assertThat(register("X-Forwarded-For", "203.0.113.40", "Origin", origin,
                "X-Forwarded-Proto", "http", "X-Forwarded-Port", String.valueOf(port)))
                .as("same origin with the forwarded port").isEqualTo(400);
        assertThat(register("X-Forwarded-For", "203.0.113.41", "Origin", origin, "X-Forwarded-Proto", "http"))
                .as("control: without it the port becomes 80 and the origin looks foreign").isEqualTo(403);
    }

    private int register(String... headers) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/auth/register"))
                .header("Content-Type", "application/json")
                .headers(headers)
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
