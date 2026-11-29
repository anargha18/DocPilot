package com.docpilot.worker.service;

import com.docpilot.common.domain.ActionType;
import com.docpilot.common.domain.ActivityLog;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentAnalysis;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.event.DocumentAnalyzedEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.idempotency.IdempotentConsumerService;
import com.docpilot.common.model.DocumentAnalysisResult;
import com.docpilot.common.observability.CorrelationContext;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.ActivityLogRepository;
import com.docpilot.common.repository.DocumentAnalysisRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.service.DocumentEmbeddingService;
import com.docpilot.common.storage.StorageService;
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
import java.util.UUID;

/**
 * Analysis workflow for an uploaded document (findings F-06, F-07).
 *
 * <ol>
 *   <li>Short transaction: mark the document ANALYZING.</li>
 *   <li>No transaction: download, extract text, replace vector chunks (idempotent per document), call the LLM.
 *       Slow external calls never hold a database connection.</li>
 *   <li>One transaction: claim the event (idempotency), save the analysis, mark ANALYZED, audit entry, outbox event.
 *       If the event was already processed the claim fails and everything rolls back.</li>
 * </ol>
 */
@Slf4j
@Service
public class DocumentAnalysisService {

    private final DocumentRepository documentRepository;
    private final DocumentAnalysisRepository documentAnalysisRepository;
    private final ActivityLogRepository activityLogRepository;
    private final OutboxWriter outboxWriter;
    private final IdempotentConsumerService idempotentConsumerService;
    private final StorageService storageService;
    private final DocumentTextExtractor textExtractor;
    private final AiAnalysisService aiAnalysisService;
    private final DocumentEmbeddingService embeddingService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    public DocumentAnalysisService(DocumentRepository documentRepository,
                                   DocumentAnalysisRepository documentAnalysisRepository,
                                   ActivityLogRepository activityLogRepository,
                                   OutboxWriter outboxWriter,
                                   IdempotentConsumerService idempotentConsumerService,
                                   StorageService storageService,
                                   DocumentTextExtractor textExtractor,
                                   AiAnalysisService aiAnalysisService,
                                   DocumentEmbeddingService embeddingService,
                                   ObjectMapper objectMapper,
                                   PlatformTransactionManager transactionManager) {
        this.documentRepository = documentRepository;
        this.documentAnalysisRepository = documentAnalysisRepository;
        this.activityLogRepository = activityLogRepository;
        this.outboxWriter = outboxWriter;
        this.idempotentConsumerService = idempotentConsumerService;
        this.storageService = storageService;
        this.textExtractor = textExtractor;
        this.aiAnalysisService = aiAnalysisService;
        this.embeddingService = embeddingService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Runs the full analysis for one {@code document.uploaded} event.
     *
     * @throws com.docpilot.common.idempotency.DuplicateEventException if the event was already processed
     */
    public DocumentAnalysis analyze(UUID documentId, String eventId, String consumerName, String storageKey,
                                    String filename, String correlationId, String traceParent) {
        if (correlationId != null) {
            CorrelationContext.setCorrelationId(correlationId);
        }

        // 1. Mark ANALYZING (short transaction)
        Document snapshot = transactionTemplate.execute(status -> {
            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new IllegalArgumentException("Document not found: " + documentId));
            document.setStatus(DocumentStatus.ANALYZING);
            return documentRepository.save(document);
        });

        // 2. Slow external work, outside any transaction
        String key = storageKey != null ? storageKey : snapshot.getStorageKey();
        String name = filename != null ? filename : snapshot.getFilename();
        String text;
        try (InputStream stream = storageService.download(key)) {
            text = textExtractor.extractText(stream);
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read document [" + documentId + "]", e);
        }
        log.info("Extracted {} characters from document [{}]", text.length(), documentId);

        embeddingService.replaceChunks(documentId, name, text);
        DocumentAnalysisResult result = aiAnalysisService.analyzeDocument(text);

        // 3. Persist results + claim the event atomically
        return transactionTemplate.execute(status -> {
            idempotentConsumerService.claim(eventId, consumerName);

            Document document = documentRepository.findById(documentId)
                    .orElseThrow(() -> new IllegalArgumentException("Document not found: " + documentId));
            if (correlationId != null && (document.getCorrelationId() == null || document.getCorrelationId().isBlank())) {
                document.setCorrelationId(correlationId);
            }
            if (traceParent != null && (document.getTraceParent() == null || document.getTraceParent().isBlank())) {
                document.setTraceParent(traceParent);
            }

            DocumentAnalysis analysis = documentAnalysisRepository.findByDocumentId(documentId)
                    .orElseGet(() -> DocumentAnalysis.builder().document(document).build());
            analysis.setSummary(result.summary());
            analysis.setExtractedContext(result.context());
            analysis.setCategory(result.category());
            analysis.setRawExtractionJson(objectMapper.writeValueAsString(result));
            DocumentAnalysis saved = documentAnalysisRepository.save(analysis);

            document.setStatus(DocumentStatus.ANALYZED);
            documentRepository.save(document);

            activityLogRepository.save(ActivityLog.builder()
                    .documentId(documentId)
                    .actionType(ActionType.DOCUMENT_ANALYZED)
                    .details("Document analyzed: category=" + result.category()
                            + ", summary length=" + (result.summary() != null ? result.summary().length() : 0))
                    .timestamp(Instant.now())
                    .build());

            outboxWriter.append("DOCUMENT", documentId.toString(), KafkaTopics.DOCUMENT_ANALYZED,
                    newEventId -> DocumentAnalyzedEvent.builder()
                            .eventId(newEventId)
                            .documentId(documentId)
                            .correlationId(correlationId)
                            .summary(result.summary())
                            .category(result.category())
                            .extractedContext(result.context())
                            .keyFacts(result.keyFacts())
                            .analyzedAt(Instant.now())
                            .build(),
                    correlationId, traceParent != null ? traceParent : document.getTraceParent());

            log.info("Analysis completed for document [{}] (correlationId: {})", documentId, correlationId);
            return saved;
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markFailed(UUID documentId, String reason) {
        if (documentId == null) {
            log.warn("Cannot mark null documentId as FAILED (reason: {})", reason);
            return;
        }
        log.warn("Marking document [{}] as FAILED. Reason: {}", documentId, reason);
        documentRepository.findById(documentId).ifPresent(doc -> {
            doc.setStatus(DocumentStatus.FAILED);
            documentRepository.save(doc);
            activityLogRepository.save(ActivityLog.builder()
                    .documentId(documentId)
                    .actionType(ActionType.FAILED)
                    .details("Document analysis failed: " + reason)
                    .timestamp(Instant.now())
                    .build());
        });
    }
}
