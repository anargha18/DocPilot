package com.docpilot.worker.delivery;

import com.docpilot.common.domain.ActionType;
import com.docpilot.common.domain.ActivityLog;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.event.CommunicationFailedEvent;
import com.docpilot.common.event.CommunicationSentEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.idempotency.IdempotentConsumerService;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.ActivityLogRepository;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.DocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Database side of delivery, shared by the email and social channels (findings F-01, F-02, F-07).
 *
 * <p>State machine: {@code APPROVED | FAILED → SENDING → SENT | FAILED}. {@link #claimForSending} moves the
 * communication to SENDING in its own transaction with optimistic locking, so two consumers handling the same
 * approval cannot both send it. The external call happens between the two transactions, never inside one.
 * Events are written only through the outbox (no direct Kafka sends).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DeliveryStateService {

    private final CommunicationRepository communicationRepository;
    private final DocumentRepository documentRepository;
    private final ActivityLogRepository activityLogRepository;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;

    /**
     * @return the communication (with its document loaded) if this caller may send it now; empty if there is
     * nothing to do. Throws {@link IllegalArgumentException} if it does not exist, and
     * {@link org.springframework.dao.OptimisticLockingFailureException} if another consumer claimed it concurrently.
     */
    @Transactional
    public Optional<Communication> claimForSending(UUID communicationId, CommunicationType channel) {
        Communication comm = communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new IllegalArgumentException("Communication not found: " + communicationId));

        if (comm.getType() != channel) {
            log.debug("Communication [{}] is {}, not {}; skipping", communicationId, comm.getType(), channel);
            return Optional.empty();
        }
        switch (comm.getStatus()) {
            case APPROVED, FAILED -> {
                comm.setStatus(CommunicationStatus.SENDING);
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
        comm.setStatus(CommunicationStatus.SENT);
        communicationRepository.save(comm);

        Document document = comm.getDocument();
        document.setStatus(DocumentStatus.SENT);
        documentRepository.save(document);

        if (eventId != null && !idempotentConsumerService.isAlreadyProcessed(eventId, consumerName)) {
            idempotentConsumerService.claim(eventId, consumerName);
        }

        boolean email = comm.getType() == CommunicationType.EMAIL;
        activityLogRepository.save(ActivityLog.builder()
                .documentId(document.getId())
                .actionType(email ? ActionType.EMAIL_SENT : ActionType.SOCIAL_SENT)
                .details(email
                        ? "Email sent successfully to " + destination + " (messageId: " + externalId + ")"
                        : "Social media post published to " + destination + " successfully (postId: " + externalId + ")")
                .timestamp(Instant.now())
                .build());

        String correlationId = correlationId(comm);
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_SENT,
                id -> CommunicationSentEvent.builder()
                        .eventId(id)
                        .documentId(document.getId())
                        .communicationId(communicationId)
                        .correlationId(correlationId)
                        .type(comm.getType())
                        .status(CommunicationStatus.SENT)
                        .destination(destination)
                        .externalId(externalId)
                        .sentAt(Instant.now())
                        .build(),
                correlationId, document.getTraceParent());
        log.info("{} communication [{}] SENT (correlationId: {})", comm.getType(), communicationId, correlationId);
    }

    @Transactional
    public void markFailed(UUID communicationId, String reason) {
        Communication comm = load(communicationId);
        comm.setStatus(CommunicationStatus.FAILED);
        communicationRepository.save(comm);

        Document document = comm.getDocument();
        String channel = comm.getType() == CommunicationType.EMAIL ? "Email" : "Social media";
        activityLogRepository.save(ActivityLog.builder()
                .documentId(document.getId())
                .actionType(ActionType.FAILED)
                .details(channel + " delivery failed: " + reason)
                .timestamp(Instant.now())
                .build());

        String correlationId = correlationId(comm);
        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_FAILED,
                id -> CommunicationFailedEvent.builder()
                        .eventId(id)
                        .documentId(document.getId())
                        .communicationId(communicationId)
                        .correlationId(correlationId)
                        .type(comm.getType())
                        .status(CommunicationStatus.FAILED)
                        .reason(reason)
                        .failedAt(Instant.now())
                        .build(),
                correlationId, document.getTraceParent());
        log.warn("{} communication [{}] FAILED: {} (correlationId: {})", comm.getType(), communicationId, reason, correlationId);
    }

    private Communication load(UUID communicationId) {
        return communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new IllegalArgumentException("Communication not found: " + communicationId));
    }

    private static String correlationId(Communication comm) {
        if (comm.getCorrelationId() != null) {
            return comm.getCorrelationId();
        }
        if (comm.getDocument() != null && comm.getDocument().getCorrelationId() != null) {
            return comm.getDocument().getCorrelationId();
        }
        return com.docpilot.common.observability.CorrelationContext.getCorrelationId();
    }
}
