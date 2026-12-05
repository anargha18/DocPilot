package com.docpilot.api.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * Security settings ({@code docpilot.security.*}, ADR-0009). There are no secret defaults: the JWT signing secret
 * must come from the environment ({@code DOCPILOT_JWT_SECRET}), otherwise the API refuses to start (F-11).
 */
@ConfigurationProperties(prefix = "docpilot.security")
public record DocPilotSecurityProperties(
        @DefaultValue Jwt jwt,
        @DefaultValue RefreshToken refreshToken,
        /* Self-service sign-up (POST /api/v1/auth/register). New accounts always get role USER. */
        @DefaultValue("true") boolean registrationEnabled,
        @DefaultValue BootstrapAdmin bootstrapAdmin,
        @DefaultValue Cors cors) {

    /** Minimum HS256 key length (RFC 7518 section 3.2: key size >= hash output size). */
    public static final int MIN_SECRET_BYTES = 32;

    /**
     * Access tokens: HS256-signed JWTs, short-lived, validated on every request without a database lookup.
     *
     * @param secret signing secret, at least {@value #MIN_SECRET_BYTES} bytes ({@code DOCPILOT_JWT_SECRET})
     */
    public record Jwt(
            String secret,
            @DefaultValue("docpilot-api") String issuer,
            @DefaultValue("docpilot") String audience,
            @DefaultValue("PT15M") Duration accessTokenTtl) {

        public Jwt {
            if (secret == null || secret.isBlank()) {
                throw new IllegalArgumentException("docpilot.security.jwt.secret is not set. Provide DOCPILOT_JWT_SECRET "
                        + "(at least " + MIN_SECRET_BYTES + " bytes, e.g. `openssl rand -base64 48`); "
                        + "for local development run scripts/init-env.sh.");
            }
            if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
                throw new IllegalArgumentException("docpilot.security.jwt.secret must be at least " + MIN_SECRET_BYTES
                        + " bytes long");
            }
            if (accessTokenTtl.isNegative() || accessTokenTtl.isZero()) {
                throw new IllegalArgumentException("docpilot.security.jwt.access-token-ttl must be positive");
            }
        }

        @Override
        public String toString() {
            return "Jwt[issuer=" + issuer + ", audience=" + audience + ", accessTokenTtl=" + accessTokenTtl + "]";
        }
    }

    /**
     * Refresh tokens: opaque, rotated on every use, delivered in an HttpOnly cookie.
     *
     * @param ttl           lifetime of one refresh token (each refresh issues a new one)
     * @param sessionMaxAge absolute lifetime of a login session; after it the user must log in again
     * @param cookieSecure  {@code Secure} cookie attribute; only disable for plain-HTTP local development
     */
    public record RefreshToken(
            @DefaultValue("P7D") Duration ttl,
            @DefaultValue("P30D") Duration sessionMaxAge,
            @DefaultValue("docpilot_refresh") String cookieName,
            @DefaultValue("/api/v1/auth") String cookiePath,
            @DefaultValue("true") boolean cookieSecure) {

        public RefreshToken {
            if (ttl.compareTo(sessionMaxAge) > 0) {
                throw new IllegalArgumentException("docpilot.security.refresh-token.ttl must not exceed session-max-age");
            }
        }
    }

    /**
     * Creates the first administrator at startup if both values are set and no account with this email exists.
     * An existing account is never modified.
     */
    public record BootstrapAdmin(String email, String password) {

        public boolean isConfigured() {
            return email != null && !email.isBlank() && password != null && !password.isBlank();
        }

        @Override
        public String toString() {
            return "BootstrapAdmin[email=" + email + "]";
        }
    }

    /** Browser origins allowed to call the API with credentials. Wildcards are rejected. */
    public record Cors(@DefaultValue("http://localhost:5173") List<String> allowedOrigins) {

        public Cors {
            allowedOrigins = allowedOrigins.stream().map(String::trim).filter(origin -> !origin.isEmpty()).toList();
            if (allowedOrigins.stream().anyMatch(origin -> origin.contains("*"))) {
                throw new IllegalArgumentException("docpilot.security.cors.allowed-origins must list explicit origins; "
                        + "wildcards are not allowed together with credentials");
            }
        }
    }
}
