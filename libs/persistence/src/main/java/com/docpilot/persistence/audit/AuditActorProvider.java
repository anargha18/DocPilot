package com.docpilot.persistence.audit;

import java.util.Optional;

/**
 * Supplies the user who triggered the current operation (the API reads the authenticated user).
 * Without a provider, or when it returns empty, the actor is {@value AuditTrail#SYSTEM_ACTOR} with no id.
 */
@FunctionalInterface
public interface AuditActorProvider {
    Optional<AuditActor> currentActor();
}
