package com.docpilot.api.security;

import com.docpilot.domain.RefreshToken;
import com.docpilot.domain.RefreshTokenRevocation;
import com.docpilot.persistence.RefreshTokenRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Opaque refresh tokens with rotation and reuse detection (ADR-0009).
 * <ul>
 *   <li>The raw token (256 random bits) is only ever sent to the client; the database stores its SHA-256 hash.</li>
 *   <li>Every refresh revokes the presented token ({@code ROTATED}) and issues a new one in the same family.</li>
 *   <li>Presenting a rotated token again means it was copied: the whole family is revoked
 *       ({@code REUSE_DETECTED}) and the legitimate holder has to log in again.</li>
 * </ul>
 * Methods that change tokens require the caller's transaction ({@link Propagation#MANDATORY}), so the token change
 * commits together with the rest of the login/refresh.
 */
@Slf4j
@Service
public class RefreshTokenService {

    private static final int TOKEN_BYTES = 32;
    private static final Duration PURGE_GRACE = Duration.ofDays(1);

    private final RefreshTokenRepository repository;
    private final DocPilotSecurityProperties.RefreshToken properties;
    private final TransactionTemplate transactionTemplate;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(RefreshTokenRepository repository, DocPilotSecurityProperties securityProperties,
                               PlatformTransactionManager transactionManager) {
        this.repository = repository;
        this.properties = securityProperties.refreshToken();
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** First refresh token of a new login session. */
    @Transactional(propagation = Propagation.MANDATORY)
    public IssuedRefreshToken startSession(UUID userId) {
        String raw = newRawToken();
        RefreshToken token = repository.save(RefreshToken.startSession(userId, hash(raw), Instant.now(),
                properties.ttl(), properties.sessionMaxAge()));
        return new IssuedRefreshToken(raw, token.getExpiresAt());
    }

    /**
     * Exchanges a refresh token for a new one. Never throws for a bad token: the result says why it was rejected,
     * so a family revocation (reuse detected) still commits before the caller answers 401.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Rotation rotate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Rotation.rejected(Rejection.MISSING);
        }
        Optional<RefreshToken> found = repository.findByTokenHashForUpdate(hash(rawToken));
        if (found.isEmpty()) {
            return Rotation.rejected(Rejection.UNKNOWN);
        }
        RefreshToken token = found.get();
        Instant now = Instant.now();
        if (token.wasRotated()) {
            int revoked = repository.revokeFamily(token.getFamilyId(), RefreshTokenRevocation.REUSE_DETECTED, now);
            log.warn("Refresh token reuse detected for user [{}], family [{}]: revoked {} active token(s)",
                    token.getUserId(), token.getFamilyId(), revoked);
            return Rotation.rejected(Rejection.REUSED);
        }
        if (token.isRevoked()) {
            return Rotation.rejected(Rejection.REVOKED);
        }
        if (!token.isActive(now)) {
            return Rotation.rejected(Rejection.EXPIRED);
        }
        String raw = newRawToken();
        RefreshToken next = token.rotate(hash(raw), now, properties.ttl());
        repository.save(token);
        repository.save(next);
        return new Rotation(token.getUserId(), new IssuedRefreshToken(raw, next.getExpiresAt()), null);
    }

    /** Logout: revokes the session (family) the token belongs to. Unknown tokens are ignored. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeSession(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        repository.findByTokenHashForUpdate(hash(rawToken)).ifPresent(token ->
                repository.revokeFamily(token.getFamilyId(), RefreshTokenRevocation.LOGOUT, Instant.now()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeAllForUser(UUID userId, RefreshTokenRevocation reason) {
        repository.revokeAllForUser(userId, reason, Instant.now());
    }

    /** Deletes sessions that ended more than a day ago; they can never be used again. */
    @Scheduled(cron = "${docpilot.security.refresh-token.purge-cron:0 17 3 * * *}")
    public void purgeEndedSessions() {
        Integer deleted = transactionTemplate.execute(status ->
                repository.deleteSessionsEndedBefore(Instant.now().minus(PURGE_GRACE)));
        if (deleted != null && deleted > 0) {
            log.info("Purged {} refresh token(s) of ended sessions", deleted);
        }
    }

    public static String hash(String rawToken) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(rawToken.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private String newRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record IssuedRefreshToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedRefreshToken[expiresAt=" + expiresAt + "]";
        }
    }

    public enum Rejection { MISSING, UNKNOWN, EXPIRED, REVOKED, REUSED }

    /** Either a new token for {@code userId}, or a {@code rejection}. */
    public record Rotation(UUID userId, IssuedRefreshToken token, Rejection rejection) {
        static Rotation rejected(Rejection rejection) {
            return new Rotation(null, null, rejection);
        }

        public boolean isRejected() {
            return rejection != null;
        }
    }
}
