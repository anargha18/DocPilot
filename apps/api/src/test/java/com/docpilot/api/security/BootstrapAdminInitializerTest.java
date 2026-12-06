package com.docpilot.api.security;

import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.persistence.UserRepository;
import com.docpilot.persistence.testsupport.NoOpTransactionManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BootstrapAdminInitializerTest {

    private final UserRepository users = mock(UserRepository.class);
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();

    @Test
    @DisplayName("Creates the configured admin when the email is free")
    void createsAdmin() {
        when(users.findByEmail("root@docpilot.test")).thenReturn(Optional.empty());
        when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));

        initializer("Root@DocPilot.test", "a-long-admin-password").run(new DefaultApplicationArguments());

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(users).save(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("root@docpilot.test");
        assertThat(saved.getValue().getRole()).isEqualTo(UserRole.ADMIN);
        assertThat(encoder.matches("a-long-admin-password", saved.getValue().getPasswordHash())).isTrue();
    }

    @Test
    @DisplayName("Never modifies an existing account")
    void leavesExistingAccount() {
        User existing = User.register("root@docpilot.test", "{bcrypt}x", null, UserRole.ADMIN);
        when(users.findByEmail("root@docpilot.test")).thenReturn(Optional.of(existing));

        initializer("root@docpilot.test", "a-long-admin-password").run(new DefaultApplicationArguments());

        verify(users, never()).save(any());
    }

    @Test
    @DisplayName("Does nothing without configuration; refuses to start with a weak password")
    void noConfigurationOrWeakPassword() {
        initializer(null, null).run(new DefaultApplicationArguments());
        verifyNoInteractions(users);

        assertThatThrownBy(() -> initializer("root@docpilot.test", "short").run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 12 characters");
    }

    private BootstrapAdminInitializer initializer(String email, String password) {
        DocPilotSecurityProperties properties = new DocPilotSecurityProperties(
                new DocPilotSecurityProperties.Jwt("x".repeat(32), "docpilot-api", "docpilot", Duration.ofMinutes(15)),
                new DocPilotSecurityProperties.RefreshToken(Duration.ofDays(7), Duration.ofDays(30), "docpilot_refresh",
                        "/api/v1/auth", true),
                true,
                new DocPilotSecurityProperties.BootstrapAdmin(email, password),
                new DocPilotSecurityProperties.Cors(List.of("http://localhost:5173")));
        return new BootstrapAdminInitializer(properties, users, encoder, new NoOpTransactionManager());
    }
}
