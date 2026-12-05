package com.docpilot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Append-only audit trail entry: who did what to which entity, with a structured JSON payload.
 * The table rejects updates with a trigger; {@link Immutable} keeps Hibernate from ever issuing one.
 * The identity id gives a stable order for events written in the same instant.
 */
@Getter
@Entity
@Immutable
@Table(name = "audit_events")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", updatable = false, nullable = false)
    private Long id;

    @Column(name = "document_id", nullable = false, updatable = false)
    private UUID documentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "entity_type", nullable = false, updatable = false, length = 20)
    private AuditEntityType entityType;

    @Column(name = "entity_id", nullable = false, updatable = false)
    private UUID entityId;

    @Enumerated(EnumType.STRING)
    @Column(name = "action", nullable = false, updatable = false, length = 50)
    private AuditAction action;

    /** Human-readable actor at the time (the user's email, or {@code system}). */
    @Column(name = "actor", nullable = false, updatable = false, length = 320)
    private String actor;

    /** The acting user's id; null when the system acted (worker, relay). */
    @Column(name = "actor_id", updatable = false)
    private UUID actorId;

    @Column(name = "summary", updatable = false, columnDefinition = "TEXT")
    private String summary;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, updatable = false, columnDefinition = "jsonb")
    private String payload;

    @Column(name = "correlation_id", updatable = false)
    private String correlationId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    public AuditEvent(UUID documentId, AuditEntityType entityType, UUID entityId, AuditAction action, String actor,
                      String summary, String payload, String correlationId, Instant occurredAt) {
        this(documentId, entityType, entityId, action, actor, null, summary, payload, correlationId, occurredAt);
    }

    public AuditEvent(UUID documentId, AuditEntityType entityType, UUID entityId, AuditAction action, String actor,
                      UUID actorId, String summary, String payload, String correlationId, Instant occurredAt) {
        this.actorId = actorId;
        this.documentId = Objects.requireNonNull(documentId, "documentId");
        this.entityType = Objects.requireNonNull(entityType, "entityType");
        this.entityId = Objects.requireNonNull(entityId, "entityId");
        this.action = Objects.requireNonNull(action, "action");
        this.actor = Objects.requireNonNull(actor, "actor");
        this.summary = summary;
        this.payload = payload != null ? payload : "{}";
        this.correlationId = correlationId;
        this.occurredAt = occurredAt != null ? occurredAt : Instant.now();
    }
}
