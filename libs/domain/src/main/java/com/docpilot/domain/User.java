package com.docpilot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * An account (ADR-0003). The email is the login name and is stored normalised (trimmed, lower case), so the unique
 * constraint is case-insensitive. The password is only ever held as an encoded hash.
 */
@Getter
@Entity
@Table(name = "users")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseEntity {

    public static final int MAX_EMAIL_LENGTH = 320;
    public static final int MAX_DISPLAY_NAME_LENGTH = 100;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @Column(name = "email", nullable = false, length = MAX_EMAIL_LENGTH)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "display_name", length = MAX_DISPLAY_NAME_LENGTH)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private UserRole role;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "last_login_at")
    private Instant lastLoginAt;

    /**
     * @param passwordHash an already encoded password (never the raw password)
     */
    public static User register(String email, String passwordHash, String displayName, UserRole role) {
        User user = new User();
        user.email = normalizeEmail(email);
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new IllegalArgumentException("passwordHash must not be blank");
        }
        user.passwordHash = passwordHash;
        user.displayName = normalizeDisplayName(displayName);
        user.role = Objects.requireNonNull(role, "role");
        user.enabled = true;
        return user;
    }

    /** Trims and lower-cases an email address; rejects blank or over-long values. */
    public static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("email must not be blank");
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_EMAIL_LENGTH) {
            throw new IllegalArgumentException("email must be at most " + MAX_EMAIL_LENGTH + " characters");
        }
        return normalized;
    }

    public void recordLogin(Instant when) {
        this.lastLoginAt = Objects.requireNonNull(when, "when");
    }

    public void disable() {
        this.enabled = false;
    }

    public void enable() {
        this.enabled = true;
    }

    public boolean isAdmin() {
        return role == UserRole.ADMIN;
    }

    private static String normalizeDisplayName(String displayName) {
        if (displayName == null || displayName.isBlank()) {
            return null;
        }
        String trimmed = displayName.trim();
        if (trimmed.length() > MAX_DISPLAY_NAME_LENGTH) {
            throw new IllegalArgumentException("displayName must be at most " + MAX_DISPLAY_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    @Override
    public String toString() {
        // Never print the password hash
        return "User[" + getId() + ", " + email + ", " + role + (enabled ? "" : ", disabled") + "]";
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof User other && getId() != null && Objects.equals(getId(), other.getId()));
    }

    @Override
    public int hashCode() {
        return User.class.hashCode();
    }
}
