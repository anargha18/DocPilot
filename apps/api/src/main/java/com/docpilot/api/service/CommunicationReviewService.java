package com.docpilot.api.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.EmailContent;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationApprovedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The human review step: one edit, then approve or reject. The rules live on {@link Communication};
 * this service loads, persists, audits and emits {@code communication.approved} through the outbox.
 * Reviewing a communication never changes its document (separate lifecycles, F-10). Only the owner of the document
 * may review its communications; for anyone else they do not exist (404, F-11).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunicationReviewService {

    private final CommunicationRepository communicationRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final PipelineObservations observations;

    /**
     * Applies the user's single edit. For email, a {@code null} subject keeps the current subject, unless the body
     * starts with a {@code Subject:} line (the format older clients send), which is split out.
     */
    @Transactional
    public Communication editCommunication(UUID ownerId, UUID communicationId, String subject, String body) {
        Communication comm = load(ownerId, communicationId);
        if (body == null || body.isBlank()) {
            throw new IllegalArgumentException("Edited content must not be blank");
        }
        String newSubject = subject;
        String newBody = body;
        if (comm.getType() == CommunicationType.EMAIL && (subject == null || subject.isBlank())) {
            EmailContent parsed = EmailContent.parse(body);
            newSubject = parsed.subject();
            newBody = parsed.body();
        }
        comm.edit(newSubject, newBody);
        communicationRepository.save(comm);

        auditTrail.communication(comm, AuditAction.COMMUNICATION_EDITED,
                "Edited " + comm.getType() + " communication",
                Map.of("revision", comm.getRevisions().size(), "bodyLength", comm.getBody().length()));
        log.info("Communication [{}] edited (editCount: {})", comm.getId(), comm.getEditCount());
        return comm;
    }

    /** Convenience for callers that send the whole text (email subject as a leading {@code Subject:} line). */
    @Transactional
    public Communication editCommunication(UUID ownerId, UUID communicationId, String content) {
        return editCommunication(ownerId, communicationId, null, content);
    }

    @Transactional
    public Communication approveCommunication(UUID ownerId, UUID communicationId) {
        Communication comm = load(ownerId, communicationId);
        String correlationId = comm.getCorrelationId() != null
                ? comm.getCorrelationId() : comm.getDocument().getCorrelationId();
        if (correlationId != null) {
            CorrelationContext.setCorrelationId(correlationId);
        }

        return observations.stage("approval", comm.getDocumentId(), () -> approve(comm, ownerId, correlationId));
    }

    private Communication approve(Communication comm, UUID approver, String correlationId) {
        Instant now = Instant.now();
        comm.approve(now, approver);
        communicationRepository.save(comm);
        auditTrail.communication(comm, AuditAction.COMMUNICATION_APPROVED,
                "Approved " + comm.getType() + " communication", Map.of("type", comm.getType()));

        // Emit communication.approved via the transactional outbox (event id = outbox id, F-12)
        UUID communicationId = comm.getId();
        UUID documentId = comm.getDocumentId();
        CommunicationType type = comm.getType();
        String subject = comm.getSubject();
        String body = comm.getBody();
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_APPROVED,
                eventId -> CommunicationApprovedEvent.builder()
                        .eventId(eventId)
                        .documentId(documentId)
                        .communicationId(communicationId)
                        .correlationId(correlationId)
                        .type(type)
                        .subject(subject)
                        .approvedContent(body)
                        .status(comm.getStatus())
                        .approvedAt(now)
                        .build(),
                correlationId);

        log.info("Communication [{}] approved; communication.approved queued (correlationId: {})", communicationId, correlationId);
        return comm;
    }

    /** Rejects a draft. The pipeline stops for this communication: no event is emitted. */
    @Transactional
    public Communication rejectCommunication(UUID ownerId, UUID communicationId) {
        Communication comm = load(ownerId, communicationId);
        comm.reject();
        communicationRepository.save(comm);
        auditTrail.communication(comm, AuditAction.COMMUNICATION_REJECTED,
                "Rejected " + comm.getType() + " communication", Map.of("type", comm.getType()));
        log.info("Communication [{}] rejected", comm.getId());
        return comm;
    }

    private Communication load(UUID ownerId, UUID communicationId) {
        if (communicationId == null) {
            throw new IllegalArgumentException("Communication ID cannot be null");
        }
        return communicationRepository.findByIdAndOwner(communicationId, ownerId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
    }
}
