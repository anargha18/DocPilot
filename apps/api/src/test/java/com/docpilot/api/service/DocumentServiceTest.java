package com.docpilot.api.service;

import com.docpilot.api.dto.AuditEventResponse;
import com.docpilot.api.dto.DocumentResponse;
import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEntityType;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.api.dto.PageResponse;
import com.docpilot.api.events.DocumentEventStream;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.storage.StorageException;
import com.docpilot.storage.StorageService;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.NoOpTransactionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DocumentServiceTest {

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private AuditEventRepository auditEventRepository;

    @Mock
    private AuditTrail auditTrail;

    @Mock
    private OutboxWriter outboxWriter;

    @Mock
    private StorageService storageService;

    @Mock
    private CommunicationRepository communicationRepository;

    private DocumentService documentService;

    @BeforeEach
    void setUp() {
        documentService = new DocumentService(documentRepository, auditEventRepository, communicationRepository,
                new DocumentEventStream(java.time.Duration.ofMinutes(1)), auditTrail, outboxWriter, storageService,
                PipelineObservations.noop(), new NoOpTransactionManager(), JsonMapper.builder().build());
    }

    @Test
    @DisplayName("uploadDocument should throw IllegalArgumentException when file is null or empty")
    void uploadDocument_EmptyFile_ThrowsException() {
        assertThatThrownBy(() -> documentService.uploadDocument(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot upload an empty file");

        MockMultipartFile emptyFile = new MockMultipartFile("file", "test.txt", "text/plain", new byte[0]);
        assertThatThrownBy(() -> documentService.uploadDocument(emptyFile))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Cannot upload an empty file");

        verify(storageService, never()).upload(anyString(), any(), anyString());
        verify(documentRepository, never()).save(any());
    }

    @Test
    @DisplayName("uploadDocument stores the file, persists an UPLOADED document with checksum, audits, and writes the outbox event")
    void uploadDocument_ValidFile_Success() {
        byte[] bytes = "Q3 quarterly report content".getBytes();
        MockMultipartFile file = new MockMultipartFile("file", "q3_report.pdf", "application/pdf", bytes);
        String generatedKey = "documents/uuid/q3_report.pdf";
        when(storageService.upload(eq("q3_report.pdf"), eq(bytes), eq("application/pdf"))).thenReturn(generatedKey);
        UUID docId = UUID.randomUUID();
        when(documentRepository.save(any(Document.class))).thenAnswer(i -> DomainFixtures.withId(i.getArgument(0), docId));

        DocumentResponse response = documentService.uploadDocument(file);

        assertThat(response.id()).isEqualTo(docId);
        assertThat(response.filename()).isEqualTo("q3_report.pdf");
        assertThat(response.status()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(response.fileSize()).isEqualTo(bytes.length);
        assertThat(response.checksumSha256()).hasSize(64).matches("[0-9a-f]+");

        ArgumentCaptor<Document> docCaptor = ArgumentCaptor.forClass(Document.class);
        verify(documentRepository).save(docCaptor.capture());
        assertThat(docCaptor.getValue().getStorageKey()).isEqualTo(generatedKey);

        verify(auditTrail).document(eq(docCaptor.getValue()), eq(AuditAction.DOCUMENT_UPLOADED), anyString(), any());

        // The payload carries the outbox event id (F-12)
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Function<UUID, Object>> payloadCaptor = ArgumentCaptor.forClass(Function.class);
        verify(outboxWriter).append(eq("DOCUMENT"), eq(docId.toString()), eq("document.uploaded"),
                payloadCaptor.capture(), any());
        UUID eventId = UUID.randomUUID();
        DocumentUploadedEvent payload = (DocumentUploadedEvent) payloadCaptor.getValue().apply(eventId);
        assertThat(payload.getEventId()).isEqualTo(eventId);
        assertThat(payload.getDocumentId()).isEqualTo(docId);
        assertThat(payload.getStorageKey()).isEqualTo(generatedKey);
    }

    @Test
    @DisplayName("F-04: when object storage fails, the upload fails and no database rows or events are written")
    void uploadDocument_StorageDown_FailsWithoutWrites() {
        MockMultipartFile file = new MockMultipartFile("file", "q3_report.pdf", "application/pdf", "data".getBytes());
        when(storageService.upload(anyString(), any(), anyString()))
                .thenThrow(new StorageException("connection refused", null));

        assertThatThrownBy(() -> documentService.uploadDocument(file)).isInstanceOf(StorageException.class);

        verify(documentRepository, never()).save(any());
        verifyNoInteractions(auditTrail, outboxWriter);
    }

    @Test
    @DisplayName("getDocument returns the document")
    void getDocument_Found_ReturnsResponse() {
        Document document = DomainFixtures.withId(DomainFixtures.readyDocument("policy.docx"));
        when(documentRepository.findById(document.getId())).thenReturn(Optional.of(document));

        DocumentResponse response = documentService.getDocument(document.getId());

        assertThat(response.id()).isEqualTo(document.getId());
        assertThat(response.filename()).isEqualTo("policy.docx");
        assertThat(response.status()).isEqualTo(DocumentStatus.READY);
    }

    @Test
    @DisplayName("getDocument throws NotFoundException (HTTP 404) for an unknown id")
    void getDocument_NotFound_ThrowsException() {
        UUID docId = UUID.randomUUID();
        when(documentRepository.findById(docId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> documentService.getDocument(docId))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("Document not found");
    }

    @Test
    @DisplayName("listDocuments returns documents newest first")
    void listDocuments_ReturnsOrderedList() {
        Document doc1 = DomainFixtures.withId(DomainFixtures.uploadedDocument("a.txt"));
        Document doc2 = DomainFixtures.withId(DomainFixtures.readyDocument("b.txt"));
        when(documentRepository.findAll(any(org.springframework.data.domain.Pageable.class)))
                .thenAnswer(i -> new org.springframework.data.domain.PageImpl<>(List.of(doc2, doc1), i.getArgument(0), 2));

        PageResponse<DocumentResponse> result = documentService.listDocuments(0, 20);

        assertThat(result.items()).extracting(DocumentResponse::filename).containsExactly("b.txt", "a.txt");
        assertThat(result.totalElements()).isEqualTo(2);
        assertThatThrownBy(() -> documentService.listDocuments(0, 101)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("getActivityHistory validates the id, returns 404 for unknown documents, and maps the audit trail")
    void getActivityHistory_Scenarios() {
        assertThatThrownBy(() -> documentService.getActivityHistory(null)).isInstanceOf(IllegalArgumentException.class);

        UUID unknown = UUID.randomUUID();
        when(documentRepository.existsById(unknown)).thenReturn(false);
        assertThatThrownBy(() -> documentService.getActivityHistory(unknown)).isInstanceOf(NotFoundException.class);

        UUID docId = UUID.randomUUID();
        when(documentRepository.existsById(docId)).thenReturn(true);
        AuditEvent uploaded = new AuditEvent(docId, AuditEntityType.DOCUMENT, docId, AuditAction.DOCUMENT_UPLOADED,
                "testuser", "Uploaded", "{\"fileSize\":10}", null, Instant.now());
        AuditEvent analyzed = new AuditEvent(docId, AuditEntityType.DOCUMENT, docId, AuditAction.DOCUMENT_ANALYZED,
                "system", "Analyzed", "{}", null, Instant.now());
        when(auditEventRepository.findByDocumentIdOrderByIdAsc(docId)).thenReturn(List.of(uploaded, analyzed));

        List<AuditEventResponse> history = documentService.getActivityHistory(docId);

        assertThat(history).extracting(AuditEventResponse::action)
                .containsExactly(AuditAction.DOCUMENT_UPLOADED, AuditAction.DOCUMENT_ANALYZED);
        assertThat(history.get(0).actor()).isEqualTo("testuser");
        assertThat(history.get(0).details().get("fileSize").asInt()).isEqualTo(10);
    }
}
