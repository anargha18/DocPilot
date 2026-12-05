package com.docpilot.persistence;

import com.docpilot.domain.RefreshToken;
import com.docpilot.domain.RefreshTokenRevocation;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    /**
     * Loads a token for rotation with a row lock, so two concurrent refreshes with the same token are serialised:
     * the second one sees the token already rotated (and treats it as reuse).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM RefreshToken t WHERE t.tokenHash = :hash")
    Optional<RefreshToken> findByTokenHashForUpdate(@Param("hash") String tokenHash);

    List<RefreshToken> findByFamilyIdOrderByIssuedAtAsc(UUID familyId);

    /** Revokes every still-active token of a login session. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.revokedAt = :now, t.revokedReason = :reason, t.version = t.version + 1 "
            + "WHERE t.familyId = :familyId AND t.revokedAt IS NULL")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("reason") RefreshTokenRevocation reason,
                     @Param("now") Instant now);

    /** Revokes every still-active token of a user (account disabled). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE RefreshToken t SET t.revokedAt = :now, t.revokedReason = :reason, t.version = t.version + 1 "
            + "WHERE t.userId = :userId AND t.revokedAt IS NULL")
    int revokeAllForUser(@Param("userId") UUID userId, @Param("reason") RefreshTokenRevocation reason,
                         @Param("now") Instant now);

    /** Deletes tokens whose session ended before the cutoff (they can never be used again). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM RefreshToken t WHERE t.sessionExpiresAt < :cutoff")
    int deleteSessionsEndedBefore(@Param("cutoff") Instant cutoff);
}
