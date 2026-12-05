package com.docpilot.api.security;

import com.docpilot.persistence.audit.AuditActorProvider;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Audit actor = the authenticated user's name (becomes a user id once the users table exists, Phase 5). */
@Component
public class SecurityContextAuditActorProvider implements AuditActorProvider {

    @Override
    public Optional<String> currentActor() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }
        return Optional.ofNullable(authentication.getName());
    }
}
