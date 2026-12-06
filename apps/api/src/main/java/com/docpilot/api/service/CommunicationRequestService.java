package com.docpilot.api.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationRequestedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Asks for a communication to be generated (finding F-05). The HTTP request only records the request and a
 * {@code communication.requested} event in one transaction and returns immediately; the worker calls the LLM and the
 * client follows progress over Server-Sent Events or by polling the communication. Only the document's owner may
 * request or retry (F-11).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunicationRequestService {

    private final DocumentRepository documentRepository;
    private final CommunicationRepository communicationRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;

    /** @throws com.docpilot.domain.InvalidStateTransitionException if the document is not READY (409) */
    @Transactional
    public Communication request(UUID ownerId, UUID documentId, CommunicationType type, String tone,
                                 String targetPlatform) {
        if (type == null) {
            throw new IllegalArgumentException("Communication type is required (EMAIL or SOCIAL)");
        }
        Document document = documentRepository.findByIdAndOwnerId(documentId, ownerId)
                .orElseThrow(() -> new NotFoundException("Document", documentId));
        String correlationId = document.getCorrelationId() != null
                ? document.getCorrelationId() : CorrelationContext.getOrGenerateCorrelationId(null);

        Communication communication = communicationRepository.save(
                Communication.request(document, type, tone, targetPlatform, correlationId));

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("type", type);
        details.put("tone", communication.getTone());
        details.put("targetPlatform", communication.getTargetPlatform());
        auditTrail.communication(communication, AuditAction.COMMUNICATION_REQUESTED, "Requested " + type + " draft", details);
        publishRequested(communication);
        log.info("{} communication [{}] requested for document [{}]", type, communication.getId(), documentId);
        return communication;
    }

    /** Requests generation again after it failed for good (Kafka retries exhausted). */
    @Transactional
    public Communication retry(UUID ownerId, UUID communicationId) {
        Communication communication = communicationRepository.findByIdAndOwner(communicationId, ownerId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
        communication.retryGeneration();
        communicationRepository.save(communication);
        auditTrail.communication(communication, AuditAction.COMMUNICATION_REQUESTED,
                "Requested " + communication.getType() + " draft again", Map.of("retry", true));
        publishRequested(communication);
        return communication;
    }

    private void publishRequested(Communication communication) {
        UUID communicationId = communication.getId();
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_REQUESTED,
                eventId -> CommunicationRequestedEvent.builder()
                        .eventId(eventId)
                        .documentId(communication.getDocumentId())
                        .communicationId(communicationId)
                        .correlationId(communication.getCorrelationId())
                        .type(communication.getType())
                        .tone(communication.getTone())
                        .targetPlatform(communication.getTargetPlatform())
                        .status(communication.getStatus())
                        .requestedAt(Instant.now())
                        .build(),
                communication.getCorrelationId());
    }
}
