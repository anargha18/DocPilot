package com.docpilot.api.service;

import com.docpilot.api.dto.AuditEventResponse;
import com.docpilot.api.dto.CommunicationResponse;
import com.docpilot.api.dto.DocumentEventsSnapshot;
import com.docpilot.api.dto.DocumentResponse;
import com.docpilot.api.dto.PageResponse;
import com.docpilot.api.events.DocumentEventStream;
import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Document;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.observability.CorrelationContext;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.storage.StorageService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
public class DocumentService {

    public static final int MAX_PAGE_SIZE = 100;

    private final DocumentRepository documentRepository;
    private final AuditEventRepository auditEventRepository;
    private final CommunicationRepository communicationRepository;
    private final DocumentEventStream eventStream;
    private final AuditTrail auditTrail;
    private final OutboxWriter outboxWriter;
    private final StorageService storageService;
    private final PipelineObservations observations;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public DocumentService(DocumentRepository documentRepository,
                           AuditEventRepository auditEventRepository,
                           CommunicationRepository communicationRepository,
                           DocumentEventStream eventStream,
                           AuditTrail auditTrail,
                           OutboxWriter outboxWriter,
                           StorageService storageService,
                           PipelineObservations observations,
                           PlatformTransactionManager transactionManager,
                           ObjectMapper objectMapper) {
        this.documentRepository = documentRepository;
        this.auditEventRepository = auditEventRepository;
        this.communicationRepository = communicationRepository;
        this.eventStream = eventStream;
        this.auditTrail = auditTrail;
        this.outboxWriter = outboxWriter;
        this.objectMapper = objectMapper;
        this.storageService = storageService;
        this.observations = observations;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * Uploads the file to object storage, then records the document, audit event and {@code document.uploaded}
     * outbox event in one transaction. The external upload is deliberately outside the transaction: a failed upload
     * creates no rows, and a failed commit leaves at most an orphaned object (harmless, cleanable).
     */
    public DocumentResponse uploadDocument(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Cannot upload an empty file");
        }
        String correlationId = CorrelationContext.getOrGenerateCorrelationId(null);
        return observations.stage("upload", null, () -> upload(file, correlationId));
    }

    private DocumentResponse upload(MultipartFile file, String correlationId) {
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
        String checksum = sha256(content);

        // 2. Database rows + outbox event, atomically
        Document document = transactionTemplate.execute(status -> {
            Document saved = documentRepository.save(Document.uploaded(originalFilename, storageKey, contentType,
                    file.getSize(), checksum, correlationId));

            auditTrail.document(saved, AuditAction.DOCUMENT_UPLOADED, "Document uploaded: " + originalFilename,
                    Map.of("filename", originalFilename, "contentType", contentType,
                            "fileSize", file.getSize(), "checksumSha256", checksum));

            outboxWriter.append("DOCUMENT", saved.getId().toString(), KafkaTopics.DOCUMENT_UPLOADED,
                    eventId -> DocumentUploadedEvent.builder()
                            .eventId(eventId)
                            .documentId(saved.getId())
                            .filename(saved.getFilename())
                            .storageKey(saved.getStorageKey())
                            .contentType(saved.getContentType())
                            .fileSize(saved.getFileSize())
                            .uploadTimestamp(saved.getCreatedAt())
                            .correlationId(correlationId)
                            .build(),
                    correlationId);
            return saved;
        });

        log.info("Document [{}] uploaded and document.uploaded event queued (correlationId: {})",
                document.getId(), correlationId);
        return DocumentResponse.from(document);
    }

    @Transactional(readOnly = true)
    public DocumentResponse getDocument(UUID id) {
        Document document = documentRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Document", id));
        return DocumentResponse.from(document);
    }

    @Transactional(readOnly = true)
    public PageResponse<DocumentResponse> listDocuments(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("page must be >= 0 and size between 1 and " + MAX_PAGE_SIZE);
        }
        return PageResponse.of(documentRepository.findAll(
                PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "createdAt"))), DocumentResponse::from);
    }

    /** Opens the document's event stream, starting with a snapshot of its current state. */
    @Transactional(readOnly = true)
    public SseEmitter subscribe(UUID documentId) {
        Document document = documentRepository.findById(documentId)
                .orElseThrow(() -> new NotFoundException("Document", documentId));
        List<CommunicationResponse> communications = communicationRepository.findByDocument_IdOrderByCreatedAtAsc(documentId)
                .stream().map(CommunicationResponse::from).toList();
        return eventStream.subscribe(documentId,
                new DocumentEventsSnapshot(DocumentResponse.from(document), communications));
    }

    @Transactional(readOnly = true)
    public List<AuditEventResponse> getActivityHistory(UUID documentId) {
        if (documentId == null) {
            throw new IllegalArgumentException("Document ID cannot be null");
        }
        if (!documentRepository.existsById(documentId)) {
            throw new NotFoundException("Document", documentId);
        }
        return auditEventRepository.findByDocumentIdOrderByIdAsc(documentId)
                .stream()
                .map(event -> AuditEventResponse.from(event, objectMapper))
                .toList();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
