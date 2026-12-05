package com.docpilot.common.service;

import com.docpilot.common.audit.AuditTrail;
import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.EmailContent;
import com.docpilot.common.domain.NotFoundException;
import com.docpilot.common.event.ContentApprovedEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.observability.CorrelationContext;
import com.docpilot.common.observability.DocPilotTracer;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.CommunicationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The human review step: one edit, then approve or reject. The rules live on {@link Communication};
 * this service loads, persists, audits and emits {@code content.approved} through the outbox.
 * Reviewing a communication never changes its document (separate lifecycles, F-10).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunicationReviewService {

    private final CommunicationRepository communicationRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final ObjectProvider<DocPilotTracer> tracerProvider;

    /**
     * Applies the user's single edit. For email, a {@code null} subject keeps the current subject, unless the body
     * starts with a {@code Subject:} line (the format older clients send), which is split out.
     */
    @Transactional
    public Communication editCommunication(UUID communicationId, String subject, String body) {
        Communication comm = load(communicationId);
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
    public Communication editCommunication(UUID communicationId, String content) {
        return editCommunication(communicationId, null, content);
    }

    @Transactional
    public Communication approveCommunication(UUID communicationId) {
        Communication comm = load(communicationId);
        String correlationId = comm.getCorrelationId() != null
                ? comm.getCorrelationId() : comm.getDocument().getCorrelationId();
        if (correlationId != null) {
            CorrelationContext.setCorrelationId(correlationId);
        }

        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        DocPilotTracer.TraceScope stageScope = tracer != null
                ? tracer.startStageSpan("approval", correlationId, comm.getDocumentId().toString(),
                        comm.getDocument().getTraceParent())
                : null;
        try {
            Instant now = Instant.now();
            comm.approve(now);
            communicationRepository.save(comm);
            auditTrail.communication(comm, AuditAction.COMMUNICATION_APPROVED,
                    "Approved " + comm.getType() + " communication", Map.of("type", comm.getType()));

            // Emit content.approved via the transactional outbox (event id = outbox id, F-12)
            String traceParent = stageScope != null ? stageScope.getTraceParent() : comm.getDocument().getTraceParent();
            UUID documentId = comm.getDocumentId();
            CommunicationType type = comm.getType();
            String subject = comm.getSubject();
            String body = comm.getBody();
            outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.CONTENT_APPROVED,
                    eventId -> ContentApprovedEvent.builder()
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
                    correlationId, traceParent);

            log.info("Communication [{}] approved; content.approved queued (correlationId: {})", comm.getId(), correlationId);
            return comm;
        } catch (RuntimeException e) {
            if (stageScope != null) {
                stageScope.markFailed(e);
            }
            throw e;
        } finally {
            if (stageScope != null) {
                stageScope.close();
            }
        }
    }

    /** Rejects a draft. The pipeline stops for this communication: no event is emitted. */
    @Transactional
    public Communication rejectCommunication(UUID communicationId) {
        Communication comm = load(communicationId);
        comm.reject();
        communicationRepository.save(comm);
        auditTrail.communication(comm, AuditAction.COMMUNICATION_REJECTED,
                "Rejected " + comm.getType() + " communication", Map.of("type", comm.getType()));
        log.info("Communication [{}] rejected", comm.getId());
        return comm;
    }

    private Communication load(UUID communicationId) {
        if (communicationId == null) {
            throw new IllegalArgumentException("Communication ID cannot be null");
        }
        return communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
    }
}
