package com.docpilot.persistence;

import com.docpilot.domain.Document;
import com.docpilot.domain.RefreshToken;
import com.docpilot.domain.RefreshTokenRevocation;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V10: users, refresh tokens and document ownership on real PostgreSQL. */
@Transactional
class UserAndRefreshTokenRepositoryTest extends PostgresIntegrationTest {

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED) // each violation would abort a shared transaction
    @DisplayName("Emails are unique and must be stored normalised (database constraints back the domain rules)")
    void emailConstraints() {
        userRepository.saveAndFlush(User.register("unique@docpilot.test", "{bcrypt}x", null, UserRole.USER));
        assertThat(userRepository.findByEmail("unique@docpilot.test")).isPresent();

        assertThatThrownBy(() -> userRepository.saveAndFlush(
                User.register("UNIQUE@docpilot.test", "{bcrypt}y", null, UserRole.USER)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update("INSERT INTO users (id, email, password_hash, role) "
                + "VALUES (gen_random_uuid(), 'Mixed@Case.test', 'x', 'USER')"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbcTemplate.update("INSERT INTO users (id, email, password_hash, role) "
                + "VALUES (gen_random_uuid(), 'root@docpilot.test', 'x', 'SUPERUSER')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Documents need an existing owner; lookups and pages are scoped to the owner")
    void documentOwnership() {
        User alice = userRepository.save(User.register("alice@docpilot.test", "{bcrypt}x", null, UserRole.USER));
        User bob = userRepository.save(User.register("bob@docpilot.test", "{bcrypt}x", null, UserRole.USER));
        Document doc = documentRepository.saveAndFlush(DomainFixtures.uploadedDocument(alice.getId(), "a.txt"));

        assertThat(documentRepository.findByIdAndOwnerId(doc.getId(), alice.getId())).isPresent();
        assertThat(documentRepository.findByIdAndOwnerId(doc.getId(), bob.getId())).isEmpty();
        assertThat(documentRepository.existsByIdAndOwnerId(doc.getId(), bob.getId())).isFalse();
        assertThat(documentRepository.findByOwnerId(bob.getId(), PageRequest.of(0, 10))).isEmpty();
        assertThat(documentRepository.findByOwnerId(alice.getId(), PageRequest.of(0, 10))).containsExactly(doc);

        assertThatThrownBy(() -> documentRepository.saveAndFlush(
                DomainFixtures.uploadedDocument(UUID.randomUUID(), "orphan.txt")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("Refresh tokens: lookup by hash, family revocation, purge of ended sessions")
    void refreshTokens() {
        User user = userRepository.save(User.register("tokens@docpilot.test", "{bcrypt}x", null, UserRole.USER));
        Instant now = Instant.now();
        RefreshToken first = RefreshToken.startSession(user.getId(), "a".repeat(64), now, Duration.ofDays(7),
                Duration.ofDays(30));
        RefreshToken second = first.rotate("b".repeat(64), now, Duration.ofDays(7));
        refreshTokenRepository.save(first);
        refreshTokenRepository.saveAndFlush(second);

        assertThat(refreshTokenRepository.findByTokenHashForUpdate("b".repeat(64))).contains(second);
        assertThat(refreshTokenRepository.revokeFamily(first.getFamilyId(), RefreshTokenRevocation.REUSE_DETECTED, now))
                .as("only the still-active token is revoked").isEqualTo(1);
        assertThat(refreshTokenRepository.findByFamilyIdOrderByIssuedAtAsc(first.getFamilyId()))
                .extracting(RefreshToken::getRevokedReason)
                .containsExactlyInAnyOrder(RefreshTokenRevocation.ROTATED, RefreshTokenRevocation.REUSE_DETECTED);

        RefreshToken ended = RefreshToken.startSession(user.getId(), "c".repeat(64), now.minus(Duration.ofDays(40)),
                Duration.ofDays(7), Duration.ofDays(30));
        refreshTokenRepository.saveAndFlush(ended);
        assertThat(refreshTokenRepository.deleteSessionsEndedBefore(now.minus(Duration.ofDays(1)))).isEqualTo(1);
        assertThat(refreshTokenRepository.findById(ended.getId())).isEmpty();
        assertThat(refreshTokenRepository.findById(second.getId())).isPresent();
    }
}
