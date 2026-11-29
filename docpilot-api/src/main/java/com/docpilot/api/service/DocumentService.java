package com.docpilot.api.service;

import com.docpilot.api.dto.ActivityLogResponse;
import com.docpilot.api.dto.DocumentResponse;
import com.docpilot.common.domain.ActionType;
import com.docpilot.common.domain.ActivityLog;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.event.DocumentUploadedEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.observability.CorrelationContext;
import com.docpilot.common.observability.DocPilotTracer;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.ActivityLogRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.storage.StorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final ActivityLogRepository activityLogRepository;
    private final OutboxWriter outboxWriter;
    private final StorageService storageService;
    private final ObjectProvider<DocPilotTracer> tracerProvider;
    private final TransactionTemplate transactionTemplate;

    public DocumentService(DocumentRepository documentRepository,
                           ActivityLogRepository activityLogRepository,
                           OutboxWriter outboxWriter,
                           StorageService storageService,
                           ObjectProvider<DocPilotTracer> tracerProvider,
                           PlatformTransactionManager transactionManager) {
        this.documentRepository = documentRepository;
        this.activityLogRepository = activityLogRepository;
        this.outboxWriter = outboxWriter;
        this.storageService = storageService;
        this.tracerProvider = tracerProvider;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Uploads the file to object storage, then records the document, audit entry and {@code document.uploaded}
     * outbox event in one transaction. The external upload is deliberately outside the transaction: a failed upload
     * creates no rows, and a failed commit leaves at most an orphaned object (harmless, cleanable).
     */
    public DocumentResponse uploadDocument(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Cannot upload an empty file");
        }

        String correlationId = CorrelationContext.getOrGenerateCorrelationId(null);
        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        DocPilotTracer.TraceScope stageScope = tracer != null ? tracer.startStageSpan("upload", correlationId, null, null) : null;

        try {
            String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unnamed";
            String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
            byte[] content;
            try {
                content = file.getBytes();
            } catch (IOException e) {
                throw new UncheckedIOException("Failed to read uploaded file contents", e);
            }

            // 1. Object storage (throws StorageException if unavailable; no silent fallback, F-04)
            String storageKey = storageService.upload(originalFilename, content, contentType);
            String traceParent = stageScope != null ? stageScope.getTraceParent() : null;

            // 2. Database rows + outbox event, atomically
            Document document = transactionTemplate.execute(status -> {
                Document saved = documentRepository.save(Document.builder()
                        .filename(originalFilename)
                        .storageKey(storageKey)
                        .contentType(contentType)
                        .fileSize(file.getSize())
                        .uploadTimestamp(Instant.now())
                        .status(DocumentStatus.UPLOADED)
                        .correlationId(correlationId)
                        .traceParent(traceParent)
                        .build());

                activityLogRepository.save(ActivityLog.builder()
                        .documentId(saved.getId())
                        .actionType(ActionType.DOCUMENT_UPLOADED)
                        .details("Document uploaded: " + originalFilename + " (" + file.getSize() + " bytes)")
                        .build());

                outboxWriter.append("DOCUMENT", saved.getId().toString(), KafkaTopics.DOCUMENT_UPLOADED,
                        eventId -> DocumentUploadedEvent.builder()
                                .eventId(eventId)
                                .documentId(saved.getId())
                                .filename(saved.getFilename())
                                .storageKey(saved.getStorageKey())
                                .contentType(saved.getContentType())
                                .fileSize(saved.getFileSize())
                                .uploadTimestamp(saved.getUploadTimestamp())
                                .correlationId(correlationId)
                                .build(),
                        correlationId, traceParent);
                return saved;
            });

            if (stageScope != null) {
                stageScope.getSpan().setAttribute("document.id", document.getId().toString());
            }
            log.info("Document [{}] uploaded and document.uploaded event queued (correlationId: {})",
                    document.getId(), correlationId);
            return DocumentResponse.from(document);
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

    @Transactional(readOnly = true)
    public DocumentResponse getDocument(UUID id) {
        Document document = documentRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Document not found: " + id));
        return DocumentResponse.from(document);
    }

    @Transactional(readOnly = true)
    public List<DocumentResponse> listDocuments() {
        return documentRepository.findAllByOrderByUploadTimestampDesc()
                .stream()
                .map(DocumentResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ActivityLogResponse> getActivityHistory(UUID documentId) {
        if (documentId == null) {
            throw new IllegalArgumentException("Document ID cannot be null");
        }
        return activityLogRepository.findByDocumentIdOrderByTimestampAsc(documentId)
                .stream()
                .map(ActivityLogResponse::from)
                .toList();
    }
}
