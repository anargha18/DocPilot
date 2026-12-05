package com.docpilot.api.security;

import com.docpilot.persistence.audit.AuditActor;
import com.docpilot.persistence.audit.AuditActorProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Audit actor = the authenticated user: id in {@code actor_id}, email in {@code actor}. */
@Component
public class SecurityContextAuditActorProvider implements AuditActorProvider {

    @Override
    public Optional<AuditActor> currentActor() {
        return AuthenticatedUser.from(SecurityContextHolder.getContext().getAuthentication())
                .map(user -> new AuditActor(user.id(), user.email() != null ? user.email() : user.id().toString()));
    }
}
