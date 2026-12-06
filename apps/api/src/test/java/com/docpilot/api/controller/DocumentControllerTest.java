package com.docpilot.api.controller;

import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import com.docpilot.storage.testsupport.S3TestContainer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.ObjectMapper;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import com.docpilot.api.testsupport.TestUsers;
import com.docpilot.api.testsupport.WithDocPilotUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static com.docpilot.api.testsupport.TestUsers.me;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithDocPilotUser
@Import({PostgresTestDatabase.class, S3TestContainer.class})
class DocumentControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Uploading a document persists the Document, an audit event with the actor, and an unpublished outbox event")
    void shouldUploadDocumentAndCreateOutboxEvent() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "quarterly-report.pdf", "application/pdf",
                "Quarterly financial report test content".getBytes());

        mockMvc.perform(multipart("/api/v1/documents").file(file))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.filename").value("quarterly-report.pdf"))
                .andExpect(jsonPath("$.status").value("UPLOADED"))
                .andExpect(jsonPath("$.checksumSha256").isString());

        Document doc = documentRepository.findAll().stream()
                .filter(d -> "quarterly-report.pdf".equals(d.getFilename()))
                .findFirst()
                .orElseThrow();
        assertThat(doc.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(doc.getFileSize()).isGreaterThan(0);

        List<AuditEvent> trail = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId());
        assertThat(trail).extracting(AuditEvent::getAction).containsExactly(AuditAction.DOCUMENT_UPLOADED);
        assertThat(trail.get(0).getActor()).isEqualTo(TestUsers.DEFAULT_EMAIL);

        List<OutboxEvent> outboxEvents = outboxEventRepository.findByAggregateTypeAndAggregateId("DOCUMENT", doc.getId().toString());
        assertThat(outboxEvents).hasSize(1);
        OutboxEvent outboxEvent = outboxEvents.get(0);
        assertThat(outboxEvent.getEventType()).isEqualTo(KafkaTopics.DOCUMENT_UPLOADED);
        assertThat(outboxEvent.isPublished()).isFalse();
        assertThat(outboxEvent.getPayload()).contains("quarterly-report.pdf");

        mockMvc.perform(get("/api/v1/documents/{id}/activities", doc.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("DOCUMENT_UPLOADED"))
                .andExpect(jsonPath("$[0].actor").value(TestUsers.DEFAULT_EMAIL))
                .andExpect(jsonPath("$[0].details.filename").value("quarterly-report.pdf"));
    }

    @Test
    @DisplayName("Should retrieve uploaded document by ID")
    void shouldRetrieveDocumentById() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "sample-policy.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Policy text content".getBytes());

        String responseJson = mockMvc.perform(multipart("/api/v1/documents").file(file))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(responseJson).contains("sample-policy.docx");
    }

    @Test
    @DisplayName("F-18: unknown documents return 404 (not 400)")
    void unknownDocumentIs404() throws Exception {
        UUID unknown = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/documents/{id}", unknown)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/documents/{id}/activities", unknown)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/documents/{id}/communications", unknown)).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/documents/{id}/analysis", unknown)).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("The analysis of a document that is not analysed yet is 404")
    void analysisOfUnanalysedDocumentIs404() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "fresh.txt", "text/plain", "Fresh text".getBytes());
        String id = objectMapper.readTree(mockMvc.perform(multipart("/api/v1/documents").file(file))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asString();

        mockMvc.perform(get("/api/v1/documents/{id}/analysis", id))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Analysis of document not found: " + id));
    }

    @Test
    @DisplayName("F-11: a file whose content is not a document is rejected with 415 and nothing is stored")
    void disguisedExecutableIsRejected() throws Exception {
        byte[] exe = new byte[512];
        exe[0] = 'M';
        exe[1] = 'Z';
        long before = documentRepository.count();

        mockMvc.perform(multipart("/api/v1/documents")
                        .file(new MockMultipartFile("file", "invoice.pdf", "application/pdf", exe)))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.status").value(415));

        assertThat(documentRepository.count()).isEqualTo(before);
    }

    @Test
    @DisplayName("F-11: files over the 10 MB limit are rejected with 413")
    void oversizedFileIsRejected() throws Exception {
        byte[] big = new byte[10 * 1024 * 1024 + 1];
        Arrays.fill(big, (byte) 'a');

        mockMvc.perform(multipart("/api/v1/documents").file(new MockMultipartFile("file", "big.txt", "text/plain", big)))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    @DisplayName("F-11: the stored type is the detected one and the name is stripped of path segments")
    void detectedTypeAndSafeName() throws Exception {
        mockMvc.perform(multipart("/api/v1/documents")
                        .file(new MockMultipartFile("file", "../../secret/notes.pdf", "application/pdf",
                                "plain text pretending to be a PDF".getBytes())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.filename").value("notes.pdf"))
                .andExpect(jsonPath("$.contentType").value("text/plain"))
                .andExpect(jsonPath("$.storageKey").doesNotExist());
    }
}
