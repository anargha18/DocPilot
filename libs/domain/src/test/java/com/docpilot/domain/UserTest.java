package com.docpilot.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UserTest {

    @Test
    @DisplayName("Emails are normalised (trimmed, lower case); blank or over-long emails are rejected")
    void emailNormalisation() {
        User user = User.register("  Alice@Example.COM ", "{bcrypt}hash", "  Alice  ", UserRole.USER);
        assertThat(user.getEmail()).isEqualTo("alice@example.com");
        assertThat(user.getDisplayName()).isEqualTo("Alice");
        assertThat(user.isEnabled()).isTrue();
        assertThatThrownBy(() -> User.normalizeEmail(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> User.normalizeEmail("a".repeat(321))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("A user needs an encoded password and a role; toString never shows the hash")
    void requiredFields() {
        assertThatThrownBy(() -> User.register("a@b.c", " ", null, UserRole.USER)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> User.register("a@b.c", "{bcrypt}x", null, null)).isInstanceOf(NullPointerException.class);
        assertThat(User.register("a@b.c", "{bcrypt}secret-hash", null, UserRole.USER).toString()).doesNotContain("secret-hash");
    }

    @Test
    @DisplayName("Admins are also users; login time and enabled flag are tracked")
    void rolesAndState() {
        assertThat(UserRole.ADMIN.grantedRoles()).containsExactly("USER", "ADMIN");
        assertThat(UserRole.USER.grantedRoles()).containsExactly("USER");
        User user = User.register("a@b.c", "{bcrypt}x", null, UserRole.ADMIN);
        assertThat(user.isAdmin()).isTrue();
        Instant now = Instant.now();
        user.recordLogin(now);
        assertThat(user.getLastLoginAt()).isEqualTo(now);
        user.disable();
        assertThat(user.isEnabled()).isFalse();
        user.enable();
        assertThat(user.isEnabled()).isTrue();
    }
}
