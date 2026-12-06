package com.docpilot.api.testsupport;

import com.docpilot.api.security.AuthenticatedUser;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.persistence.UserRepository;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Instant;
import java.util.UUID;

/** Accounts and authentications for API tests. */
public final class TestUsers {

    public static final String DEFAULT_EMAIL = "testuser@docpilot.test";
    /** Password hash that matches nothing; for accounts that never log in with a password. */
    public static final String UNUSABLE_HASH = "{bcrypt}!test";

    private TestUsers() {
    }

    /** Id of the user the current test runs as ({@link WithDocPilotUser}). */
    public static UUID me() {
        return AuthenticatedUser.current().id();
    }

    public static User create(UserRepository repository, String email, UserRole role) {
        return repository.findByEmail(User.normalizeEmail(email))
                .orElseGet(() -> repository.save(User.register(email, UNUSABLE_HASH, null, role)));
    }

    /** Authenticates one MockMvc request as the given user. */
    public static RequestPostProcessor as(User user) {
        return SecurityMockMvcRequestPostProcessors.authentication(authentication(user));
    }

    static JwtAuthenticationToken authentication(User user) {
        Instant now = Instant.now();
        Jwt jwt = Jwt.withTokenValue("test-token")
                .header("alg", "HS256")
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .claim("roles", user.getRole().grantedRoles())
                .issuedAt(now)
                .expiresAt(now.plusSeconds(3600))
                .build();
        return new JwtAuthenticationToken(jwt, user.getRole().grantedRoles().stream()
                .map(role -> new SimpleGrantedAuthority("ROLE_" + role)).toList(), user.getId().toString());
    }
}
