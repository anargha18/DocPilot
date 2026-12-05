package com.docpilot.api.security;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * The caller of the current request, taken from the validated access token. Controllers receive it as a method
 * parameter ({@link AuthenticatedUserArgumentResolver}) and pass {@link #id()} to services, which scope every
 * query to the owner (F-11).
 *
 * @param roles role names without the {@code ROLE_} prefix (USER, ADMIN)
 */
public record AuthenticatedUser(UUID id, String email, Set<String> roles) {

    public AuthenticatedUser {
        Objects.requireNonNull(id, "id");
        roles = Set.copyOf(roles);
    }

    public boolean isAdmin() {
        return roles.contains("ADMIN");
    }

    /** The user of the current request; fails if the request is not authenticated with an access token. */
    public static AuthenticatedUser current() {
        return from(SecurityContextHolder.getContext().getAuthentication())
                .orElseThrow(() -> new AuthenticationCredentialsNotFoundException("No authenticated user"));
    }

    public static Optional<AuthenticatedUser> from(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            Jwt jwt = jwtAuthentication.getToken();
            UUID id;
            try {
                id = UUID.fromString(jwt.getSubject());
            } catch (IllegalArgumentException | NullPointerException e) {
                return Optional.empty();
            }
            Set<String> roles = authentication.getAuthorities().stream()
                    .map(GrantedAuthority::getAuthority)
                    .filter(Objects::nonNull)
                    .filter(authority -> authority.startsWith("ROLE_"))
                    .map(authority -> authority.substring("ROLE_".length()))
                    .collect(Collectors.toSet());
            return Optional.of(new AuthenticatedUser(id, jwt.getClaimAsString(JwtConfiguration.EMAIL_CLAIM), roles));
        }
        return Optional.empty();
    }
}
