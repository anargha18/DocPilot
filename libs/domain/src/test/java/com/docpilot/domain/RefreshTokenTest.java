package com.docpilot.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefreshTokenTest {

    private static final UUID USER = UUID.randomUUID();
    private static final Duration TTL = Duration.ofDays(7);
    private static final Duration SESSION = Duration.ofDays(30);

    @Test
    @DisplayName("Rotation revokes the old token (ROTATED), links it to the new one and keeps the family")
    void rotation() {
        Instant now = Instant.now();
        RefreshToken first = RefreshToken.startSession(USER, "hash-1", now, TTL, SESSION);
        assertThat(first.isActive(now)).isTrue();
        assertThat(first.getExpiresAt()).isEqualTo(now.plus(TTL));

        RefreshToken second = first.rotate("hash-2", now.plusSeconds(60), TTL);

        assertThat(first.isActive(now.plusSeconds(61))).isFalse();
        assertThat(first.wasRotated()).isTrue();
        assertThat(first.getReplacedBy()).isEqualTo(second.getId());
        assertThat(second.getFamilyId()).isEqualTo(first.getFamilyId());
        assertThat(second.getSessionExpiresAt()).isEqualTo(first.getSessionExpiresAt());
        assertThatThrownBy(() -> first.rotate("hash-3", now.plusSeconds(120), TTL))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("A rotated token never lives past the session's absolute expiry")
    void sessionCapsExpiry() {
        Instant start = Instant.now();
        Duration session = Duration.ofDays(10);
        RefreshToken token = RefreshToken.startSession(USER, "h1", start, TTL, session);
        RefreshToken next = token.rotate("h2", start.plus(Duration.ofDays(5)), TTL);
        assertThat(next.getExpiresAt()).isEqualTo(start.plus(session));
    }

    @Test
    @DisplayName("Expired tokens are inactive; revoking keeps the first reason")
    void expiryAndRevocation() {
        Instant now = Instant.now();
        RefreshToken token = RefreshToken.startSession(USER, "h", now, Duration.ofMinutes(1), SESSION);
        assertThat(token.isActive(now.plus(Duration.ofMinutes(2)))).isFalse();

        token.revoke(RefreshTokenRevocation.LOGOUT, now);
        token.revoke(RefreshTokenRevocation.REUSE_DETECTED, now.plusSeconds(1));
        assertThat(token.getRevokedReason()).isEqualTo(RefreshTokenRevocation.LOGOUT);
        assertThat(token.wasRotated()).isFalse();
        assertThat(RefreshToken.startSession(USER, "secret-hash-value", now, TTL, SESSION).toString())
                .doesNotContain("secret-hash-value");
    }
}
