package com.docpilot.api.controller;

import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEvent;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.domain.OutboxEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.repository.AuditEventRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.repository.OutboxEventRepository;
import com.docpilot.common.testsupport.PostgresTestDatabase;
import com.docpilot.common.testsupport.S3TestContainer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithMockUser(username = "testuser", roles = {"USER", "ADMIN"})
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
        assertThat(trail.get(0).getActor()).isEqualTo("testuser");

        List<OutboxEvent> outboxEvents = outboxEventRepository.findByAggregateTypeAndAggregateId("DOCUMENT", doc.getId().toString());
        assertThat(outboxEvents).hasSize(1);
        OutboxEvent outboxEvent = outboxEvents.get(0);
        assertThat(outboxEvent.getEventType()).isEqualTo(KafkaTopics.DOCUMENT_UPLOADED);
        assertThat(outboxEvent.isPublished()).isFalse();
        assertThat(outboxEvent.getPayload()).contains("quarterly-report.pdf");

        mockMvc.perform(get("/api/v1/documents/{id}/activities", doc.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].action").value("DOCUMENT_UPLOADED"))
                .andExpect(jsonPath("$[0].actor").value("testuser"))
                .andExpect(jsonPath("$[0].details.filename").value("quarterly-report.pdf"));
    }

    @Test
    @DisplayName("Should retrieve uploaded document by ID")
    void shouldRetrieveDocumentById() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "sample-policy.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Policy text content".getBytes());

        String responseJson = mockMvc.perform(multipart("/api/v1/documents/upload").file(file))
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
    }
}
