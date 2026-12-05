package com.docpilot.worker.delivery;

import com.docpilot.common.audit.AuditTrail;
import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.NotFoundException;
import com.docpilot.common.event.CommunicationFailedEvent;
import com.docpilot.common.event.CommunicationSentEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.idempotency.IdempotentConsumerService;
import com.docpilot.common.observability.CorrelationContext;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.CommunicationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Database side of delivery, shared by the email and social channels (findings F-01, F-02, F-07).
 *
 * <p>State machine (on {@link Communication}): {@code APPROVED | FAILED -> SENDING -> SENT | FAILED}.
 * {@link #claimForSending} moves the communication to SENDING in its own transaction with optimistic locking, so two
 * consumers handling the same approval cannot both send it. The external call happens between the two transactions,
 * never inside one. Events are written only through the outbox (no direct Kafka sends). Delivery never changes the
 * document (separate lifecycles).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliveryStateService {

    private final CommunicationRepository communicationRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;

    /**
     * @return the communication (with its document loaded) if this caller may send it now; empty if there is
     * nothing to do. Throws {@link NotFoundException} if it does not exist, and
     * {@link org.springframework.dao.OptimisticLockingFailureException} if another consumer claimed it concurrently.
     */
    @Transactional
    public Optional<Communication> claimForSending(UUID communicationId, CommunicationType channel) {
        Communication comm = load(communicationId);

        if (comm.getType() != channel) {
            log.debug("Communication [{}] is {}, not {}; skipping", communicationId, comm.getType(), channel);
            return Optional.empty();
        }
        switch (comm.getStatus()) {
            case APPROVED, FAILED -> {
                comm.startSending();
                communicationRepository.saveAndFlush(comm); // version check happens here
                return Optional.of(comm);
            }
            case SENT -> {
                log.info("Communication [{}] already SENT; skipping duplicate delivery", communicationId);
                return Optional.empty();
            }
            case SENDING -> {
                // Either another consumer is sending right now, or a worker crashed mid-send. Resending could
                // deliver twice, so this is left for an operator (at-most-once for external side effects).
                log.warn("Communication [{}] is already SENDING; not resending automatically", communicationId);
                return Optional.empty();
            }
            default -> {
                log.error("Communication [{}] is {}; only APPROVED or FAILED communications can be delivered",
                        communicationId, comm.getStatus());
                return Optional.empty();
            }
        }
    }

    @Transactional
    public void markSent(UUID communicationId, String eventId, String consumerName,
                         String destination, String externalId) {
        Communication comm = load(communicationId);
        Instant now = Instant.now();
        comm.markSent(destination, externalId, now);
        communicationRepository.save(comm);

        if (eventId != null) {
            idempotentConsumerService.tryClaim(eventId, consumerName);
        }

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("type", comm.getType());
        details.put("destination", destination);
        details.put("externalId", externalId);
        details.put("attempt", comm.getDeliveryAttempts());
        auditTrail.communication(comm, AuditAction.COMMUNICATION_SENT,
                comm.getType() + " sent to " + destination, details);

        String correlationId = correlationId(comm);
        UUID documentId = comm.getDocumentId();
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_SENT,
                id -> CommunicationSentEvent.builder()
                        .eventId(id)
                        .documentId(documentId)
                        .communicationId(communicationId)
                        .correlationId(correlationId)
                        .type(comm.getType())
                        .status(comm.getStatus())
                        .destination(destination)
                        .externalId(externalId)
                        .sentAt(now)
                        .build(),
                correlationId, comm.getDocument().getTraceParent());
        log.info("{} communication [{}] SENT (correlationId: {})", comm.getType(), communicationId, correlationId);
    }

    @Transactional
    public void markFailed(UUID communicationId, String reason) {
        Communication comm = load(communicationId);
        comm.markDeliveryFailed(reason);
        communicationRepository.save(comm);

        auditTrail.communication(comm, AuditAction.COMMUNICATION_DELIVERY_FAILED,
                comm.getType() + " delivery failed",
                Map.of("type", comm.getType(), "reason", reason != null ? reason : "unknown",
                        "attempt", comm.getDeliveryAttempts()));

        String correlationId = correlationId(comm);
        UUID documentId = comm.getDocumentId();
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_FAILED,
                id -> CommunicationFailedEvent.builder()
                        .eventId(id)
                        .documentId(documentId)
                        .communicationId(communicationId)
                        .correlationId(correlationId)
                        .type(comm.getType())
                        .status(comm.getStatus())
                        .reason(reason)
                        .failedAt(Instant.now())
                        .build(),
                correlationId, comm.getDocument().getTraceParent());
        log.warn("{} communication [{}] FAILED: {} (correlationId: {})", comm.getType(), communicationId, reason, correlationId);
    }

    private Communication load(UUID communicationId) {
        return communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
    }

    private static String correlationId(Communication comm) {
        if (comm.getCorrelationId() != null) {
            return comm.getCorrelationId();
        }
        if (comm.getDocument().getCorrelationId() != null) {
            return comm.getDocument().getCorrelationId();
        }
        return CorrelationContext.getCorrelationId();
    }
}
