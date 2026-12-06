package com.docpilot.api.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;

/**
 * The refresh token travels only in an HttpOnly cookie (ADR-0009): page scripts cannot read it (XSS cannot steal
 * the long-lived credential), {@code SameSite=Strict} keeps browsers from sending it with cross-site requests
 * (CSRF), and the path limits it to the auth endpoints.
 */
@Component
public class RefreshTokenCookie {

    private final DocPilotSecurityProperties.RefreshToken properties;

    public RefreshTokenCookie(DocPilotSecurityProperties securityProperties) {
        this.properties = securityProperties.refreshToken();
    }

    public ResponseCookie create(RefreshTokenService.IssuedRefreshToken token) {
        Duration maxAge = Duration.between(Instant.now(), token.expiresAt());
        return base(token.value()).maxAge(maxAge.isNegative() ? Duration.ZERO : maxAge).build();
    }

    public ResponseCookie clear() {
        return base("").maxAge(Duration.ZERO).build();
    }

    public Optional<String> read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return Optional.empty();
        }
        return Arrays.stream(cookies)
                .filter(cookie -> properties.cookieName().equals(cookie.getName()))
                .map(Cookie::getValue)
                .filter(value -> !value.isBlank())
                .findFirst();
    }

    public String name() {
        return properties.cookieName();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(properties.cookieName(), value)
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Strict")
                .path(properties.cookiePath());
    }
}
