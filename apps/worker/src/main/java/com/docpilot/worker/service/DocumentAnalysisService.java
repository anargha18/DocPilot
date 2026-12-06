package com.docpilot.worker.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.DocumentAnalysisFailedEvent;
import com.docpilot.messaging.event.DocumentAnalyzedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.ai.AiUsage;
import com.docpilot.ai.analysis.AnalysisOutcome;
import com.docpilot.ai.analysis.DocumentAnalysisResult;
import com.docpilot.ai.analysis.DocumentAnalyzer;
import com.docpilot.domain.AiProvenance;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.ai.DocumentEmbeddingService;
import com.docpilot.storage.StorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Analysis workflow for an uploaded document (findings F-06, F-07).
 *
 * <ol>
 *   <li>Short transaction: move the document to PROCESSING. A document that is already READY is skipped
 *       (a duplicate or late redelivery must not pull it back).</li>
 *   <li>No transaction: download, extract text, check the size (too large = permanent failure, before any
 *       embedding or model cost), replace vector chunks (idempotent per document), analyse (single pass or
 *       map-reduce, ADR-0011). Slow external calls never hold a database connection.</li>
 *   <li>One transaction: claim the event (idempotency), save the analysis, mark READY, audit event, outbox event.
 *       If the event was already processed the claim fails and everything rolls back.</li>
 * </ol>
 */
@Slf4j
@Service
public class DocumentAnalysisService {

    private final DocumentRepository documentRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;
    private final StorageService storageService;
    private final DocumentTextExtractor textExtractor;
    private final DocumentAnalyzer documentAnalyzer;
    private final DocumentEmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public DocumentAnalysisService(DocumentRepository documentRepository,
                                   DocumentAnalysisRepository documentAnalysisRepository,
                                   AuditTrail auditTrail,
                                   OutboxWriter outboxWriter,
                                   IdempotentConsumerService idempotentConsumerService,
                                   StorageService storageService,
                                   DocumentTextExtractor textExtractor,
                                   DocumentAnalyzer documentAnalyzer,
                                   DocumentEmbeddingService embeddingService,
                                   ObjectMapper objectMapper,
                                   PlatformTransactionManager transactionManager) {
        this.documentRepository = documentRepository;
        this.documentAnalysisRepository = documentAnalysisRepository;
        this.auditTrail = auditTrail;
        this.outboxWriter = outboxWriter;
        this.idempotentConsumerService = idempotentConsumerService;
        this.storageService = storageService;
        this.textExtractor = textExtractor;
        this.documentAnalyzer = documentAnalyzer;
        this.embeddingService = embeddingService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Runs the full analysis for one {@code document.uploaded} event.
     *
     * @return the saved analysis, or {@code null} if the document was already READY (nothing to do)
     * @throws com.docpilot.messaging.idempotency.DuplicateEventException if the event was already processed
     */
    public DocumentAnalysis analyze(UUID documentId, String eventId, String consumerName, String storageKey,
                                    String filename, String correlationId) {
        if (correlationId != null) {
            CorrelationContext.setCorrelationId(correlationId);
        }

        // 1. Move to PROCESSING (short transaction)
        Document snapshot = transactionTemplate.execute(status -> {
            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new NotFoundException("Document", documentId));
            if (document.isReady()) {
                return null;
            }
            document.startProcessing();
            return documentRepository.save(document);
        });
        if (snapshot == null) {
            log.info("Document [{}] is already READY; skipping analysis for event [{}]", documentId, eventId);
            return null;
        }

        // 2. Slow external work, outside any transaction
        String key = storageKey != null ? storageKey : snapshot.getStorageKey();
        String name = filename != null ? filename : snapshot.getFilename();
        String text;
        try (InputStream stream = storageService.download(key)) {
            text = textExtractor.extractText(stream);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read document [" + documentId + "]", e);
        }
        int tokens = documentAnalyzer.requireWithinLimit(text);
        log.info("Extracted {} characters (~{} tokens) from document [{}]", text.length(), tokens, documentId);

        embeddingService.replaceChunks(documentId, name, text);
        AnalysisOutcome outcome = documentAnalyzer.analyze(text, documentId, correlationId);
        DocumentAnalysisResult result = outcome.result();
        String category = result.category().name();

        // 3. Persist results + claim the event atomically
        return transactionTemplate.execute(status -> {
            idempotentConsumerService.claim(eventId, consumerName);

            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new NotFoundException("Document", documentId));
            document.adoptCorrelationId(correlationId);

            List<String> keyFacts = result.keyFacts() != null ? result.keyFacts() : List.of();
            DocumentAnalysis analysis = documentAnalysisRepository.findByDocumentId(documentId)
                    .orElseGet(() -> DocumentAnalysis.of(document));
            analysis.update(result.summary(), result.context(), category,
                    objectMapper.writeValueAsString(keyFacts), objectMapper.writeValueAsString(result));
            analysis.recordProvenance(provenance(outcome.usage()), outcome.strategy(), outcome.sectionCount());
            DocumentAnalysis saved = documentAnalysisRepository.save(analysis);

            document.markReady();
            documentRepository.save(document);

            Map<String, Object> details = new LinkedHashMap<>();
            details.put("category", category);
            details.put("summaryLength", result.summary() != null ? result.summary().length() : 0);
            details.put("keyFacts", keyFacts.size());
            details.put("textLength", text.length());
            details.put("strategy", outcome.strategy());
            details.put("sections", outcome.sectionCount());
            details.put("model", outcome.usage().model());
            details.put("promptVersion", outcome.usage().promptVersion());
            details.put("tokensIn", outcome.usage().tokensIn());
            details.put("tokensOut", outcome.usage().tokensOut());
            auditTrail.document(document, AuditAction.DOCUMENT_ANALYZED,
                    "Document analyzed: category=" + category, details);

            outboxWriter.append("DOCUMENT", documentId.toString(), KafkaTopics.DOCUMENT_ANALYZED,
                    newEventId -> DocumentAnalyzedEvent.builder()
                            .eventId(newEventId)
                            .documentId(documentId)
                            .correlationId(correlationId)
                            .summary(result.summary())
                            .category(category)
                            .extractedContext(result.context())
                            .keyFacts(result.keyFacts())
                            .analyzedAt(Instant.now())
                            .build(),
                    correlationId);

            log.info("Analysis completed for document [{}] (correlationId: {})", documentId, correlationId);
            return saved;
        });
    }

    /** Records a failed analysis attempt. A READY document is never downgraded. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID documentId, String reason) {
        if (documentId == null) {
            log.warn("Cannot mark null documentId as FAILED (reason: {})", reason);
            return;
        }
        documentRepository.findById(documentId).ifPresent(doc -> {
            if (!doc.getStatus().canTransitionTo(DocumentStatus.FAILED)) {
                log.warn("Document [{}] is {}; not marking it FAILED (reason: {})", documentId, doc.getStatus(), reason);
                return;
            }
            log.warn("Marking document [{}] as FAILED. Reason: {}", documentId, reason);
            doc.markFailed(reason);
            documentRepository.save(doc);
            String effectiveReason = reason != null ? reason : "unknown";
            auditTrail.document(doc, AuditAction.DOCUMENT_ANALYSIS_FAILED, "Document analysis failed",
                    Map.of("reason", effectiveReason));
            outboxWriter.append("DOCUMENT", documentId.toString(), KafkaTopics.DOCUMENT_ANALYSIS_FAILED,
                    eventId -> DocumentAnalysisFailedEvent.builder()
                            .eventId(eventId)
                            .documentId(documentId)
                            .correlationId(doc.getCorrelationId())
                            .reason(effectiveReason)
                            .failedAt(Instant.now())
                            .build(),
                    doc.getCorrelationId());
        });
    }

    static AiProvenance provenance(AiUsage usage) {
        return new AiProvenance(usage.model(), usage.promptVersion(), usage.tokensIn(), usage.tokensOut(),
                usage.latencyMs(), usage.costUsd());
    }
}
