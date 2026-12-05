package com.docpilot.persistence.audit;

import java.util.Optional;

/**
 * Supplies the name of whoever triggered the current operation (the API reads the authenticated user).
 * Without a provider, or when it returns empty, the actor is {@value AuditTrail#SYSTEM_ACTOR}.
 */
@FunctionalInterface
public interface AuditActorProvider {
    Optional<String> currentActor();
}
