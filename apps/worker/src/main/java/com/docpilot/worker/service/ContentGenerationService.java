package com.docpilot.worker.service;

import com.docpilot.ai.generation.CommunicationWriter;
import com.docpilot.ai.generation.Draft;
import com.docpilot.ai.generation.DraftRequest;
import com.docpilot.ai.generation.GroundingRetriever;
import com.docpilot.ai.generation.GroundingSource;
import com.docpilot.ai.generation.ValidatedCitation;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationGeneratedEvent;
import com.docpilot.messaging.event.CommunicationGenerationFailedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.audit.AuditTrail;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Generates the text of a requested communication in the worker (finding F-05: no LLM call inside an HTTP request).
 *
 * <ol>
 *   <li>Short transaction: {@code REQUESTED | GENERATING | GENERATION_FAILED -> GENERATING}. Anything else (already a
 *       draft, approved, ...) means the work is done and the event is skipped.</li>
 *   <li>No transaction: pick the grounding sources ({@link GroundingRetriever}) and write the draft with citations
 *       ({@link CommunicationWriter}, structured output, ADR-0011).</li>
 *   <li>One transaction: claim the event, store subject/body as revision 1 ({@code DRAFT}) with model, prompt
 *       version and citations, audit event, {@code communication.generated} outbox event.</li>
 * </ol>
 * A failure records {@code GENERATION_FAILED} (audit + {@code communication.generation-failed}) and rethrows, so the
 * Kafka error handler retries the record and finally dead-letters it (no in-process retry, F-09).
 */
@Slf4j
@Service
public class ContentGenerationService {

    private static final Set<CommunicationStatus> GENERATABLE = EnumSet.of(
            CommunicationStatus.REQUESTED, CommunicationStatus.GENERATING, CommunicationStatus.GENERATION_FAILED);
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };

    private final CommunicationRepository communicationRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;
    private final GroundingRetriever groundingRetriever;
    private final CommunicationWriter communicationWriter;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public ContentGenerationService(CommunicationRepository communicationRepository,
                                    DocumentAnalysisRepository documentAnalysisRepository,
                                    AuditTrail auditTrail,
                                    OutboxWriter outboxWriter,
                                    IdempotentConsumerService idempotentConsumerService,
                                    GroundingRetriever groundingRetriever,
                                    CommunicationWriter communicationWriter,
                                    ObjectMapper objectMapper,
                                    PlatformTransactionManager transactionManager) {
        this.communicationRepository = communicationRepository;
        this.documentAnalysisRepository = documentAnalysisRepository;
        this.auditTrail = auditTrail;
        this.outboxWriter = outboxWriter;
        this.idempotentConsumerService = idempotentConsumerService;
        this.groundingRetriever = groundingRetriever;
        this.communicationWriter = communicationWriter;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** What the generation step needs, read in the first transaction. */
    private record GenerationInput(UUID documentId, CommunicationType type, String tone, String targetPlatform,
                                   String correlationId, String summary, String context, String category,
                                   List<String> keyFacts) {
    }

    /**
     * Generates the communication for one {@code communication.requested} event.
     *
     * @return the draft, or {@code null} if there was nothing to do (already generated)
     * @throws com.docpilot.messaging.idempotency.DuplicateEventException if the event was processed concurrently
     */
    public Communication generate(UUID communicationId, String eventId, String consumerName) {
        GenerationInput input = transactionTemplate.execute(status -> start(communicationId));
        if (input == null) {
            log.info("Communication [{}] is already generated; skipping event [{}]", communicationId, eventId);
            return null;
        }
        CorrelationContext.setCorrelationId(input.correlationId());

        Draft draft;
        try {
            List<GroundingSource> sources = groundingRetriever.sources(input.documentId(), input.summary(),
                    input.keyFacts());
            DraftRequest request = new DraftRequest(input.category(), input.context(), input.summary(),
                    input.keyFacts(), input.tone(), input.targetPlatform(), sources, input.documentId(),
                    communicationId, input.correlationId());
            draft = input.type() == CommunicationType.EMAIL
                    ? communicationWriter.writeEmail(request)
                    : communicationWriter.writeSocial(request, Communication.SOCIAL_MAX_CHARS);
            log.info("Wrote {} for communication [{}] from {} sources ({} citations, {} dropped)", input.type(),
                    communicationId, sources.size(), draft.citations().size(), draft.droppedCitations());
        } catch (RuntimeException e) {
            recordFailure(communicationId, e);
            throw e;
        }
        return transactionTemplate.execute(status -> complete(communicationId, eventId, consumerName, draft));
    }

    private GenerationInput start(UUID communicationId) {
        Communication communication = communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
        if (!GENERATABLE.contains(communication.getStatus())) {
            return null;
        }
        UUID documentId = communication.getDocumentId();
        DocumentAnalysis analysis = documentAnalysisRepository.findByDocumentId(documentId)
                .orElseThrow(() -> new IllegalStateException("Document [" + documentId + "] has no analysis"));
        communication.startGeneration();
        communicationRepository.save(communication);
        return new GenerationInput(documentId, communication.getType(), communication.getTone(),
                communication.getTargetPlatform(), communication.getCorrelationId(), analysis.getSummary(),
                analysis.getExtractedContext(), analysis.getCategory(),
                objectMapper.readValue(analysis.getKeyFactsJson(), STRING_LIST));
    }

    private Communication complete(UUID communicationId, String eventId, String consumerName, Draft draft) {
        idempotentConsumerService.claim(eventId, consumerName);
        Communication communication = communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
        communication.completeGeneration(draft.subject(), draft.body(), draft.usage().model(),
                draft.usage().promptVersion(), objectMapper.writeValueAsString(draft.citations()));
        communicationRepository.save(communication);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("type", communication.getType());
        details.put("attempt", communication.getGenerationAttempts());
        details.put("bodyLength", communication.getBody().length());
        details.put("model", draft.usage().model());
        details.put("promptVersion", draft.usage().promptVersion());
        details.put("citations", draft.citations().size());
        details.put("verifiedCitations", draft.citations().stream().filter(ValidatedCitation::verified).count());
        details.put("droppedCitations", draft.droppedCitations());
        details.put("truncated", draft.truncated());
        auditTrail.communication(communication, AuditAction.COMMUNICATION_GENERATED,
                "Generated " + communication.getType() + " draft", details);

        outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.COMMUNICATION_GENERATED,
                id -> CommunicationGeneratedEvent.builder()
                        .eventId(id)
                        .documentId(communication.getDocumentId())
                        .communicationId(communicationId)
                        .correlationId(communication.getCorrelationId())
                        .type(communication.getType())
                        .subject(communication.getSubject())
                        .generatedContent(communication.getBody())
                        .status(communication.getStatus())
                        .generatedAt(Instant.now())
                        .build(),
                communication.getCorrelationId());
        log.info("Generated {} draft [{}] for document [{}]", communication.getType(), communicationId,
                communication.getDocumentId());
        return communication;
    }

    /** Records the failed attempt in its own transaction (the attempt itself had none). */
    private void recordFailure(UUID communicationId, RuntimeException error) {
        String reason = error.getClass().getSimpleName() + ": " + error.getMessage();
        log.error("Generation failed for communication [{}]: {}", communicationId, reason, error);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                Communication communication = communicationRepository.findByIdWithDocument(communicationId)
                        .orElseThrow(() -> new NotFoundException("Communication", communicationId));
                if (!communication.getStatus().canTransitionTo(CommunicationStatus.GENERATION_FAILED)) {
                    return;
                }
                communication.markGenerationFailed(reason);
                communicationRepository.save(communication);
                auditTrail.communication(communication, AuditAction.COMMUNICATION_GENERATION_FAILED,
                        "Generation failed for " + communication.getType(),
                        Map.of("reason", reason, "attempt", communication.getGenerationAttempts()));
                outboxWriter.append("COMMUNICATION", communicationId.toString(),
                        KafkaTopics.COMMUNICATION_GENERATION_FAILED,
                        id -> CommunicationGenerationFailedEvent.builder()
                                .eventId(id)
                                .documentId(communication.getDocumentId())
                                .communicationId(communicationId)
                                .correlationId(communication.getCorrelationId())
                                .type(communication.getType())
                                .status(communication.getStatus())
                                .reason(reason)
                                .attempt(communication.getGenerationAttempts())
                                .failedAt(Instant.now())
                                .build(),
                        communication.getCorrelationId());
            });
        } catch (RuntimeException recordError) {
            log.error("Could not record generation failure for communication [{}]: {}", communicationId,
                    recordError.getMessage());
        }
    }
}
