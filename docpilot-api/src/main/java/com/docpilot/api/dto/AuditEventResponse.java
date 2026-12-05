package com.docpilot.api.dto;

import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEntityType;
import com.docpilot.common.domain.AuditEvent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

/** One entry of a document's audit trail. */
public record AuditEventResponse(
        Long id,
        UUID documentId,
        AuditEntityType entityType,
        UUID entityId,
        AuditAction action,
        String actor,
        String summary,
        JsonNode details,
        Instant occurredAt
) {
    public static AuditEventResponse from(AuditEvent event, ObjectMapper objectMapper) {
        return new AuditEventResponse(event.getId(), event.getDocumentId(), event.getEntityType(), event.getEntityId(),
                event.getAction(), event.getActor(), event.getSummary(), objectMapper.readTree(event.getPayload()),
                event.getOccurredAt());
    }
}
