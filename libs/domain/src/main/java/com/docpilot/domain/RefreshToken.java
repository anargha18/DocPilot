package com.docpilot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Server-side record of an opaque refresh token (ADR-0009). Only the SHA-256 hash of the token is stored, so a
 * database leak does not leak usable tokens. Tokens are single use: {@link #rotate} replaces a token with a new one
 * in the same <em>family</em> (one login session). The family never outlives {@link #getSessionExpiresAt()}.
 */
@Getter
@Entity
@Table(name = "refresh_tokens")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "family_id", nullable = false, updatable = false)
    private UUID familyId;

    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "session_expires_at", nullable = false, updatable = false)
    private Instant sessionExpiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "revoked_reason", length = 30)
    private RefreshTokenRevocation revokedReason;

    @Column(name = "replaced_by")
    private UUID replacedBy;

    /** Optimistic locking; also tells Spring Data that a token with an assigned id is new (version null). */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    /** First token of a new login session. */
    public static RefreshToken startSession(UUID userId, String tokenHash, Instant now, Duration ttl,
                                            Duration sessionMaxAge) {
        Instant sessionExpiresAt = now.plus(sessionMaxAge);
        return new RefreshToken(userId, UUID.randomUUID(), tokenHash, now, min(now.plus(ttl), sessionExpiresAt),
                sessionExpiresAt);
    }

    private RefreshToken(UUID userId, UUID familyId, String tokenHash, Instant issuedAt, Instant expiresAt,
                         Instant sessionExpiresAt) {
        this.id = UUID.randomUUID();
        this.userId = Objects.requireNonNull(userId, "userId");
        this.familyId = Objects.requireNonNull(familyId, "familyId");
        this.tokenHash = Objects.requireNonNull(tokenHash, "tokenHash");
        this.issuedAt = Objects.requireNonNull(issuedAt, "issuedAt");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt");
        this.sessionExpiresAt = Objects.requireNonNull(sessionExpiresAt, "sessionExpiresAt");
    }

    /** Usable right now: not revoked and not expired. */
    public boolean isActive(Instant now) {
        return revokedAt == null && now.isBefore(expiresAt);
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    /** True when this token was already exchanged for a newer one; presenting it again indicates theft. */
    public boolean wasRotated() {
        return revokedReason == RefreshTokenRevocation.ROTATED;
    }

    /**
     * Exchanges this (active) token for a new one in the same family. The new token gets a fresh time to live,
     * capped at the session's absolute expiry.
     */
    public RefreshToken rotate(String newTokenHash, Instant now, Duration ttl) {
        if (!isActive(now)) {
            throw new IllegalStateException("Only an active refresh token can be rotated");
        }
        RefreshToken next = new RefreshToken(userId, familyId, newTokenHash, now,
                min(now.plus(ttl), sessionExpiresAt), sessionExpiresAt);
        revoke(RefreshTokenRevocation.ROTATED, now);
        this.replacedBy = next.id;
        return next;
    }

    /** Revokes the token; a token that is already revoked keeps its original reason. */
    public void revoke(RefreshTokenRevocation reason, Instant now) {
        if (revokedAt == null) {
            this.revokedAt = Objects.requireNonNull(now, "now");
            this.revokedReason = Objects.requireNonNull(reason, "reason");
        }
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }

    @Override
    public String toString() {
        // Never print the hash
        return "RefreshToken[" + id + ", family " + familyId + (revokedAt != null ? ", " + revokedReason : "") + "]";
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof RefreshToken other && Objects.equals(id, other.id));
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(id);
    }
}
