package com.docpilot.worker.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.EmailContent;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationGeneratedEvent;
import com.docpilot.messaging.event.CommunicationGenerationFailedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.ai.DocumentEmbeddingService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.EnumSet;
import java.util.HashMap;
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
 *   <li>No transaction: retrieve RAG chunks and call the LLM.</li>
 *   <li>One transaction: claim the event, store subject/body as revision 1 ({@code DRAFT}), audit event,
 *       {@code communication.generated} outbox event.</li>
 * </ol>
 * A failure records {@code GENERATION_FAILED} (audit + {@code communication.generation-failed}) and rethrows, so the
 * Kafka error handler retries the record and finally dead-letters it (no in-process retry, F-09).
 */
@Slf4j
@Service
public class ContentGenerationService {

    private static final int SOCIAL_MAX_CHARS = Communication.SOCIAL_MAX_CHARS;
    private static final Set<CommunicationStatus> GENERATABLE = EnumSet.of(
            CommunicationStatus.REQUESTED, CommunicationStatus.GENERATING, CommunicationStatus.GENERATION_FAILED);

    private final CommunicationRepository communicationRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;
    private final DocumentEmbeddingService documentEmbeddingService;
    private final ChatClient chatClient;
    private final TransactionTemplate transactionTemplate;

    public ContentGenerationService(CommunicationRepository communicationRepository,
                                    DocumentAnalysisRepository documentAnalysisRepository,
                                    AuditTrail auditTrail,
                                    OutboxWriter outboxWriter,
                                    IdempotentConsumerService idempotentConsumerService,
                                    DocumentEmbeddingService documentEmbeddingService,
                                    ChatClient chatClient,
                                    PlatformTransactionManager transactionManager) {
        this.communicationRepository = communicationRepository;
        this.documentAnalysisRepository = documentAnalysisRepository;
        this.auditTrail = auditTrail;
        this.outboxWriter = outboxWriter;
        this.idempotentConsumerService = idempotentConsumerService;
        this.documentEmbeddingService = documentEmbeddingService;
        this.chatClient = chatClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    private static final String EMAIL_SYSTEM_TEMPLATE = """
            You are an expert organizational communications officer for DocPilot.
            Your task is to generate a professional, ready-to-send email based strictly on the provided source document context and analysis.

            GUIDELINES:
            1. Adapt the tone to the document's category ({category}) and context ({context}). Tone guidance: {tone}.
            2. Produce a clear, compelling Subject line starting with "Subject: ".
            3. Produce a well-structured email body (greeting, key points, conclusion/next steps, professional sign-off).
            4. Grounding: All statements, facts, and figures MUST be strictly grounded in the provided source chunks. Do NOT invent facts or figures.
            5. Output format:
            Subject: <Subject Line>

            <Body>
            """;

    private static final String EMAIL_USER_TEMPLATE = """
            Please generate an organization-ready email based on the following document context:

            Category: {category}
            Context: {context}
            Summary: {summary}

            Source Document Grounding Information (Retrieved Chunks):
            {chunks}

            Generate the complete email with Subject and Body.
            """;

    private static final String SOCIAL_SYSTEM_TEMPLATE = """
            You are an expert social media communications specialist for DocPilot.
            Your task is to generate concise, public-facing copy for social media (target platform: {platform}).

            GUIDELINES:
            1. Target Platform Constraints: Strictly adhere to {platform} length constraints. The entire output MUST be under 280 characters.
            2. Content: Highlight the key announcement or core takeaway from the source document. Tone guidance: {tone}.
            3. Grounding: Every statement MUST be strictly grounded in the provided source document facts and chunks. Do NOT fabricate information.
            4. Include relevant hashtags (e.g. #DocPilot #Update).
            """;

    private static final String SOCIAL_USER_TEMPLATE = """
            Please generate a concise social media post for {platform} based on the following document context:

            Category: {category}
            Context: {context}
            Summary: {summary}

            Source Document Grounding Information (Retrieved Chunks):
            {chunks}

            Generate the public-facing copy adhering to the character limit (strictly <= 280 chars).
            """;

    /** What the generation step needs, read in the first transaction. */
    private record GenerationInput(UUID documentId, CommunicationType type, String tone, String targetPlatform,
                                   String correlationId, String summary, String context, String category) {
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

        GeneratedText text;
        try {
            String chunks = retrieveChunks(input);
            text = toText(input.type(), executePrompt(input, chunks));
        } catch (RuntimeException e) {
            recordFailure(communicationId, e);
            throw e;
        }
        return transactionTemplate.execute(status -> complete(communicationId, eventId, consumerName, text));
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
                analysis.getExtractedContext(), analysis.getCategory());
    }

    private Communication complete(UUID communicationId, String eventId, String consumerName, GeneratedText text) {
        idempotentConsumerService.claim(eventId, consumerName);
        Communication communication = communicationRepository.findByIdWithDocument(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
        communication.completeGeneration(text.subject(), text.body());
        communicationRepository.save(communication);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("type", communication.getType());
        details.put("attempt", communication.getGenerationAttempts());
        details.put("bodyLength", communication.getBody().length());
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

    private record GeneratedText(String subject, String body) {
    }

    private static GeneratedText toText(CommunicationType type, String generated) {
        if (type == CommunicationType.EMAIL) {
            EmailContent email = EmailContent.parse(generated);
            return new GeneratedText(email.subject(), email.body());
        }
        String body = generated.length() > SOCIAL_MAX_CHARS ? generated.substring(0, SOCIAL_MAX_CHARS - 3) + "..." : generated;
        return new GeneratedText(null, body);
    }

    private String retrieveChunks(GenerationInput input) {
        String query = (input.type() == CommunicationType.EMAIL ? "Email communication details: " : "Social media highlights: ")
                + input.summary();
        List<org.springframework.ai.document.Document> chunks =
                documentEmbeddingService.similaritySearchByDocument(input.documentId(), query, 4);

        StringBuilder builder = new StringBuilder();
        if (!chunks.isEmpty()) {
            for (int i = 0; i < chunks.size(); i++) {
                builder.append("Chunk ").append(i + 1).append(":\n").append(chunks.get(i).getText()).append("\n\n");
            }
        } else {
            // No chunks stored yet: fall back to the analysis itself
            builder.append(input.summary()).append("\n");
            if (input.context() != null) {
                builder.append(input.context()).append("\n");
            }
        }
        return builder.toString().trim();
    }

    private String executePrompt(GenerationInput input, String chunksContext) {
        String tone = input.tone() != null ? input.tone() : "Adapted to " + input.category() + " context";
        String platform = input.targetPlatform() != null ? input.targetPlatform() : "X/Twitter";
        Map<String, Object> model = new HashMap<>();
        model.put("category", input.category() != null ? input.category() : "GENERAL");
        model.put("context", input.context() != null ? input.context() : "");
        model.put("summary", input.summary() != null ? input.summary() : "");
        model.put("chunks", chunksContext);
        model.put("tone", tone);
        model.put("platform", platform);

        boolean email = input.type() == CommunicationType.EMAIL;
        String systemPrompt = new PromptTemplate(email ? EMAIL_SYSTEM_TEMPLATE : SOCIAL_SYSTEM_TEMPLATE).render(model);
        String userPrompt = new PromptTemplate(email ? EMAIL_USER_TEMPLATE : SOCIAL_USER_TEMPLATE).render(model);

        // Spring AI records this call as an observation (span + gen_ai metrics); Kafka retries failures (F-09)
        String result = chatClient.prompt().system(systemPrompt).user(userPrompt).call().content();
        if (result == null || result.isBlank()) {
            throw new IllegalStateException("ChatClient returned empty generated content");
        }
        return result.trim();
    }
}
