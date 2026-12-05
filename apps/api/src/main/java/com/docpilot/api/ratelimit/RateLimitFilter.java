package com.docpilot.api.ratelimit;

import com.docpilot.api.security.AuthenticatedUser;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Applies the request limits (F-11). It runs in the security filter chain after the access token was validated,
 * so authenticated requests are counted per user and the public auth endpoints per client IP. Over the limit the
 * request is answered with 429 and a {@code Retry-After} header and never reaches a controller.
 *
 * <p>The client IP is the TCP peer address. Behind a load balancer configure forwarded headers
 * ({@code server.forward-headers-strategy}) so it is the real client and not the proxy (Phase 8).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final String AUTH_PREFIX = "/api/v1/auth/";
    private static final Pattern GENERATION = Pattern.compile(
            "^/api/v1/documents/[^/]+/communications/?$|^/api/v1/communications/[^/]+/retry/?$");
    private static final Pattern UPLOAD = Pattern.compile("^/api/v1/documents/?$");

    private final RateLimiter rateLimiter;
    private final RateLimitProperties properties;
    private final ObjectMapper objectMapper;
    private final MeterRegistry meterRegistry;

    public RateLimitFilter(RateLimiter rateLimiter, RateLimitProperties properties, ObjectMapper objectMapper,
                           MeterRegistry meterRegistry) {
        this.rateLimiter = rateLimiter;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.meterRegistry = meterRegistry;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !properties.isEnabled() || !path(request).startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = path(request);
        if (path.startsWith(AUTH_PREFIX) && HttpMethod.POST.matches(request.getMethod())) {
            if (!check("auth", properties.getAuth(), "ip:" + request.getRemoteAddr(), response)) {
                return;
            }
        } else {
            Optional<AuthenticatedUser> user = AuthenticatedUser.from(SecurityContextHolder.getContext().getAuthentication());
            if (user.isPresent()) {
                String userKey = "user:" + user.get().id();
                if (!check("api", properties.getApi(), userKey, response)) {
                    return;
                }
                if (HttpMethod.POST.matches(request.getMethod())) {
                    if (UPLOAD.matcher(path).matches() && !check("upload", properties.getUpload(), userKey, response)) {
                        return;
                    }
                    if (GENERATION.matcher(path).matches()
                            && !check("generation", properties.getGeneration(), userKey, response)) {
                        return;
                    }
                }
            }
        }
        chain.doFilter(request, response);
    }

    private boolean check(String ruleName, RateLimitProperties.Rule rule, String key, HttpServletResponse response)
            throws IOException {
        RateLimiter.RateLimitDecision decision = rateLimiter.tryAcquire(ruleName + ":" + key, rule.getLimit(),
                rule.getWindow());
        if (decision.allowed()) {
            return true;
        }
        meterRegistry.counter("docpilot.ratelimit.rejected", "rule", ruleName).increment();
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", HttpStatus.TOO_MANY_REQUESTS.value());
        body.put("error", "Too Many Requests");
        body.put("message", "Rate limit exceeded; retry after " + decision.retryAfterSeconds() + " s");
        objectMapper.writeValue(response.getOutputStream(), body);
        return false;
    }

    private static String path(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }
}
