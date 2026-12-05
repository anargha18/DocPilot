package com.docpilot.persistence.audit;

import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEntityType;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Communication;
import com.docpilot.domain.Document;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.persistence.AuditEventRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Appends audit events. Like the outbox, an audit entry must commit or roll back with the change it describes,
 * so every method requires an existing transaction ({@link Propagation#MANDATORY}).
 */
@Component
public class AuditTrail {

    public static final String SYSTEM_ACTOR = "system";

    private final AuditEventRepository auditEventRepository;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<AuditActorProvider> actorProvider;

    public AuditTrail(AuditEventRepository auditEventRepository, ObjectMapper objectMapper,
                      ObjectProvider<AuditActorProvider> actorProvider) {
        this.auditEventRepository = auditEventRepository;
        this.objectMapper = objectMapper;
        this.actorProvider = actorProvider;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEvent document(Document document, AuditAction action, String summary, Map<String, ?> payload) {
        return record(document.getId(), AuditEntityType.DOCUMENT, document.getId(), action, summary, payload,
                document.getCorrelationId());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEvent communication(Communication communication, AuditAction action, String summary,
                                    Map<String, ?> payload) {
        String correlationId = communication.getCorrelationId() != null
                ? communication.getCorrelationId() : communication.getDocument().getCorrelationId();
        return record(communication.getDocumentId(), AuditEntityType.COMMUNICATION, communication.getId(), action,
                summary, payload, correlationId);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public AuditEvent record(UUID documentId, AuditEntityType entityType, UUID entityId, AuditAction action,
                             String summary, Map<String, ?> payload, String correlationId) {
        String effectiveCorrelationId = correlationId != null ? correlationId : CorrelationContext.getCorrelationId();
        Optional<AuditActor> actor = currentActor();
        return auditEventRepository.save(new AuditEvent(documentId, entityType, entityId, action,
                actor.map(AuditActor::name).orElse(SYSTEM_ACTOR), actor.map(AuditActor::id).orElse(null),
                summary, toJson(payload), effectiveCorrelationId, Instant.now()));
    }

    private Optional<AuditActor> currentActor() {
        AuditActorProvider provider = actorProvider.getIfAvailable();
        return provider != null ? provider.currentActor() : Optional.empty();
    }

    private String toJson(Map<String, ?> payload) {
        if (payload == null || payload.isEmpty()) {
            return "{}";
        }
        Map<String, Object> withoutNulls = new LinkedHashMap<>();
        payload.forEach((key, value) -> {
            if (value != null) {
                withoutNulls.put(key, value);
            }
        });
        return objectMapper.writeValueAsString(withoutNulls);
    }
}
