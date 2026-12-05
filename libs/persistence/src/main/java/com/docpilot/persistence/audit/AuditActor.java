package com.docpilot.persistence.audit;

import java.util.Objects;
import java.util.UUID;

/**
 * Who performed an audited action: the user's id (stored in {@code audit_events.actor_id}) and a readable name
 * (the email, stored in {@code audit_events.actor}).
 */
public record AuditActor(UUID id, String name) {
    public AuditActor {
        Objects.requireNonNull(id, "id");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }
}
