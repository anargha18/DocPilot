package com.docpilot.common.service;

import com.docpilot.common.ai.AiGenerationException;
import com.docpilot.common.audit.AuditTrail;
import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEntityType;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentAnalysis;
import com.docpilot.common.domain.EmailContent;
import com.docpilot.common.domain.NotFoundException;
import com.docpilot.common.event.ContentGeneratedEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.observability.CorrelationContext;
import com.docpilot.common.observability.DocPilotTracer;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.DocumentAnalysisRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.retry.RetryHelper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Generates an email or social-media draft for an analyzed document.
 *
 * <p>Transaction design (findings F-01, F-10):
 * <ol>
 *   <li>Read and validate: the document must be READY and analyzed (no writes if invalid).</li>
 *   <li>Retrieve RAG chunks and call the LLM <b>outside</b> any database transaction.</li>
 *   <li>Persist the draft (with revision 1), audit event and outbox event in <b>one</b> explicit transaction.</li>
 * </ol>
 * Generation never changes the document: documents and communications have separate lifecycles (F-10, F-15).
 * An AI failure records a {@code COMMUNICATION_GENERATION_FAILED} audit event, so the user can simply try again.
 */
@Slf4j
@Service
public class ContentGenerationService {

    private static final int SOCIAL_MAX_CHARS = Communication.SOCIAL_MAX_CHARS;

    private final DocumentRepository documentRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;
    private final CommunicationRepository communicationRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final DocumentEmbeddingService documentEmbeddingService;
    private final ChatClient chatClient;
    private final RetryHelper retryHelper;
    private final ObjectProvider<DocPilotTracer> tracerProvider;
    private final TransactionTemplate transactionTemplate;

    public ContentGenerationService(DocumentRepository documentRepository,
                                    DocumentAnalysisRepository documentAnalysisRepository,
                                    CommunicationRepository communicationRepository,
                                    AuditTrail auditTrail,
                                    OutboxWriter outboxWriter,
                                    DocumentEmbeddingService documentEmbeddingService,
                                    ChatClient chatClient,
                                    RetryHelper retryHelper,
                                    ObjectProvider<DocPilotTracer> tracerProvider,
                                    PlatformTransactionManager transactionManager) {
        this.documentRepository = documentRepository;
        this.documentAnalysisRepository = documentAnalysisRepository;
        this.communicationRepository = communicationRepository;
        this.auditTrail = auditTrail;
        this.outboxWriter = outboxWriter;
        this.documentEmbeddingService = documentEmbeddingService;
        this.chatClient = chatClient;
        this.retryHelper = retryHelper;
        this.tracerProvider = tracerProvider;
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

    public Communication generateContent(UUID documentId, CommunicationType type, String tone, String targetPlatform) {
        if (documentId == null) {
            throw new IllegalArgumentException("documentId cannot be null");
        }
        if (type == null) {
            throw new IllegalArgumentException("CommunicationType cannot be null");
        }

        // 1. Read + validate (no writes on invalid input)
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Document", documentId));
        document.requireReady();
        DocumentAnalysis analysis = documentAnalysisRepository.findByDocumentId(documentId)
                .orElseThrow(() -> new IllegalStateException("Document [" + documentId + "] has no analysis"));

        String correlationId = document.getCorrelationId() != null && !document.getCorrelationId().isBlank()
                ? document.getCorrelationId()
                : CorrelationContext.getOrGenerateCorrelationId(null);
        CorrelationContext.setCorrelationId(correlationId);

        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        DocPilotTracer.TraceScope stageScope = tracer != null
                ? tracer.startStageSpan("generation", correlationId, documentId.toString(), document.getTraceParent())
                : null;
        try {
            // 2. RAG + LLM outside any transaction
            String effectiveTone = (tone != null && !tone.isBlank()) ? tone : "Adapted to " + analysis.getCategory() + " context";
            String effectivePlatform = (targetPlatform != null && !targetPlatform.isBlank()) ? targetPlatform : "X/Twitter";
            String generatedContent;
            try {
                String chunks = retrieveChunks(documentId, analysis, type);
                generatedContent = executePrompt(type, analysis, chunks, effectiveTone, effectivePlatform);
            } catch (RuntimeException e) {
                if (stageScope != null) {
                    stageScope.markFailed(e);
                }
                recordGenerationFailure(documentId, type, e);
                throw new AiGenerationException("AI content generation failed for document " + documentId, e);
            }
            String subject = null;
            String body = generatedContent;
            if (type == CommunicationType.EMAIL) {
                EmailContent email = EmailContent.parse(generatedContent);
                subject = email.subject();
                body = email.body();
            } else if (body.length() > SOCIAL_MAX_CHARS) {
                body = body.substring(0, SOCIAL_MAX_CHARS - 3) + "...";
            }

            // 3. Persist everything atomically
            String traceParent = stageScope != null ? stageScope.getTraceParent() : document.getTraceParent();
            return persistDraft(documentId, type, targetPlatform, subject, body, correlationId, traceParent);
        } finally {
            if (stageScope != null) {
                stageScope.close();
            }
        }
    }

    private Communication persistDraft(UUID documentId, CommunicationType type, String targetPlatform,
                                       String subject, String body, String correlationId, String traceParent) {
        return transactionTemplate.execute(status -> {
            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new NotFoundException("Document", documentId));

            Communication communication = communicationRepository.save(
                    Communication.draft(document, type, subject, body, correlationId));
            UUID communicationId = communication.getId();

            Map<String, Object> details = new HashMap<>();
            details.put("type", type);
            details.put("targetPlatform", targetPlatform);
            details.put("bodyLength", body.length());
            auditTrail.communication(communication, AuditAction.COMMUNICATION_GENERATED,
                    "Generated " + type + " draft", details);

            outboxWriter.append("COMMUNICATION", communicationId.toString(), KafkaTopics.CONTENT_GENERATED,
                    eventId -> ContentGeneratedEvent.builder()
                            .eventId(eventId)
                            .documentId(documentId)
                            .communicationId(communicationId)
                            .correlationId(correlationId)
                            .type(type)
                            .subject(subject)
                            .generatedContent(communication.getBody())
                            .status(communication.getStatus())
                            .generatedAt(Instant.now())
                            .build(),
                    correlationId, traceParent);

            log.info("Generated {} draft [{}] for document [{}] (correlationId: {})", type, communicationId, documentId, correlationId);
            return communication;
        });
    }

    /** Records a failed generation attempt; the document is not touched. */
    private void recordGenerationFailure(UUID documentId, CommunicationType type, Exception error) {
        log.error("Content generation failed for document [{}] (type: {}): {}", documentId, type, error.getMessage(), error);
        try {
            transactionTemplate.executeWithoutResult(status -> auditTrail.record(documentId, AuditEntityType.DOCUMENT,
                    documentId, AuditAction.COMMUNICATION_GENERATION_FAILED,
                    "Content generation failed for " + type,
                    Map.of("type", type, "error", error.getClass().getSimpleName()), null));
        } catch (RuntimeException auditError) {
            log.error("Could not record generation failure for document [{}]: {}", documentId, auditError.getMessage());
        }
    }

    private String retrieveChunks(UUID documentId, DocumentAnalysis analysis, CommunicationType type) {
        String query = (type == CommunicationType.EMAIL ? "Email communication details: " : "Social media highlights: ")
                + analysis.getSummary();
        List<org.springframework.ai.document.Document> chunks =
                documentEmbeddingService.similaritySearchByDocument(documentId, query, 4);

        StringBuilder builder = new StringBuilder();
        if (!chunks.isEmpty()) {
            for (int i = 0; i < chunks.size(); i++) {
                builder.append("Chunk ").append(i + 1).append(":\n").append(chunks.get(i).getText()).append("\n\n");
            }
        } else {
            // No chunks stored yet: fall back to the analysis itself
            builder.append(analysis.getSummary()).append("\n");
            if (analysis.getExtractedContext() != null) {
                builder.append(analysis.getExtractedContext()).append("\n");
            }
        }
        return builder.toString().trim();
    }

    private String executePrompt(CommunicationType type, DocumentAnalysis analysis, String chunksContext,
                                 String tone, String platform) {
        Map<String, Object> model = new HashMap<>();
        model.put("category", analysis.getCategory() != null ? analysis.getCategory() : "GENERAL");
        model.put("context", analysis.getExtractedContext() != null ? analysis.getExtractedContext() : "");
        model.put("summary", analysis.getSummary() != null ? analysis.getSummary() : "");
        model.put("chunks", chunksContext);
        model.put("tone", tone);
        model.put("platform", platform);

        boolean email = type == CommunicationType.EMAIL;
        String systemPrompt = new PromptTemplate(email ? EMAIL_SYSTEM_TEMPLATE : SOCIAL_SYSTEM_TEMPLATE).render(model);
        String userPrompt = new PromptTemplate(email ? EMAIL_USER_TEMPLATE : SOCIAL_USER_TEMPLATE).render(model);

        // Synchronous request path with no outer retry, so retry here (F-09)
        String result = retryHelper.execute("openai.generate_content", () -> traced(() ->
                chatClient.prompt().system(systemPrompt).user(userPrompt).call().content()));

        if (result == null || result.isBlank()) {
            throw new IllegalStateException("ChatClient returned empty generated content");
        }
        return result.trim();
    }

    private String traced(java.util.function.Supplier<String> call) {
        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return call.get();
        }
        try {
            return tracer.recordExternalCall("openai", "generate_content", call::get);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
