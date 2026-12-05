package com.docpilot.api.controller;

import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEvent;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentAnalysis;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.domain.OutboxEvent;
import com.docpilot.common.event.KafkaTopics;
import com.docpilot.common.repository.AuditEventRepository;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.DocumentAnalysisRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.repository.OutboxEventRepository;
import com.docpilot.common.service.DocumentEmbeddingService;
import com.docpilot.common.testsupport.DomainFixtures;
import com.docpilot.common.testsupport.PostgresTestDatabase;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithMockUser(username = "testuser", roles = {"USER"})
@Import(PostgresTestDatabase.class)
class ContentGenerationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private DocumentEmbeddingService documentEmbeddingService;

    /** Spy on the mock AI bean so individual tests can inject model failures (reset automatically after each test). */
    @MockitoSpyBean(name = "chatModel")
    private ChatModel chatModel;

    private Document createAndAnalyzeDocument(String specificFact) {
        Document document = documentRepository.save(DomainFixtures.readyDocument("confidential-project-manifest.txt"));

        // Chunk and embed the source document content into the vector store
        String documentContent = """
                DocPilot Project Manifest & Technical Specification
                Category: TECHNICAL
                Context: High-security quantum telemetry research and deployment guidelines.
                Key Fact: %s
                Operational guidelines mandate strict protocol verification prior to external delivery.
                """.formatted(specificFact);

        documentEmbeddingService.replaceChunks(document.getId(), document.getFilename(), documentContent);

        DocumentAnalysis analysis = DocumentAnalysis.of(document);
        analysis.update("Technical specification detailing quantum telemetry research and operational guidelines.",
                "High-security quantum telemetry research and deployment guidelines.", "TECHNICAL",
                "[\"" + specificFact + "\"]", "{\"keyFacts\": [\"" + specificFact + "\"]}");
        documentAnalysisRepository.save(analysis);

        return document;
    }

    @Test
    @DisplayName("DOD 1: Selecting EMAIL produces draft Communication grounded with unusual specific fact")
    void shouldGenerateEmailGroundedInDocumentContentWithSpecificFact() throws Exception {
        String specificUnusualFact = "Project Chimera operates exclusively on helium-3 quantum fuel cells manufactured in Reykjavik with serial H3-9982-QX.";
        Document doc = createAndAnalyzeDocument(specificUnusualFact);

        String requestJson = """
                {
                    "type": "EMAIL"
                }
                """;

        String responseBody = mockMvc.perform(post("/api/documents/" + doc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.documentId").value(doc.getId().toString()))
                .andExpect(jsonPath("$.type").value("EMAIL"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.subject").isNotEmpty())
                .andExpect(jsonPath("$.body").isNotEmpty())
                .andReturn()
                .getResponse()
                .getContentAsString();

        // Verify that the generated email is strictly grounded with the unusual specific fact
        assertThat(responseBody).doesNotContain("Subject:"); // the subject is stored separately
        assertThat(responseBody).contains("H3-9982-QX");
        assertThat(responseBody).contains("helium-3 quantum fuel cells");

        // Verify database persistence of Communication row
        List<Communication> communications = communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId());
        assertThat(communications).hasSize(1);
        Communication comm = communications.get(0);
        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(comm.getType()).isEqualTo(CommunicationType.EMAIL);
        assertThat(comm.getBody()).contains("H3-9982-QX");
        assertThat(comm.getSubject()).isNotBlank();
        assertThat(comm.getEditCount()).isZero();

        // Generation never changes the document (separate lifecycles)
        Document updatedDoc = documentRepository.findById(doc.getId()).orElseThrow();
        assertThat(updatedDoc.getStatus()).isEqualTo(DocumentStatus.READY);

        // Audit trail records the generation with the acting user
        List<AuditEvent> trail = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId());
        assertThat(trail).extracting(AuditEvent::getAction).containsExactly(AuditAction.COMMUNICATION_GENERATED);
        assertThat(trail.get(0).getEntityId()).isEqualTo(comm.getId());
        assertThat(trail.get(0).getActor()).isEqualTo("testuser");

        // Verify Transactional Outbox event emitted for content.generated
        List<OutboxEvent> outboxEvents = outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", comm.getId().toString());
        assertThat(outboxEvents).hasSize(1);
        OutboxEvent outboxEvent = outboxEvents.get(0);
        assertThat(outboxEvent.getEventType()).isEqualTo(KafkaTopics.CONTENT_GENERATED);
        assertThat(outboxEvent.getPayload()).contains(comm.getId().toString());
        assertThat(outboxEvent.getPayload()).contains(doc.getId().toString());
        assertThat(outboxEvent.getPayload()).contains("H3-9982-QX");
    }

    @Test
    @DisplayName("DOD 1: Selecting SOCIAL produces draft Communication adhering to character constraints and grounded in unusual fact")
    void shouldGenerateSocialPostGroundedInDocumentContentWithSpecificFact() throws Exception {
        String specificUnusualFact = "Project Neptune budget allocated exactly $42,133,700 approved by Dr. Aris Thorne.";
        Document doc = createAndAnalyzeDocument(specificUnusualFact);

        String requestJson = """
                {
                    "type": "SOCIAL",
                    "targetPlatform": "X/Twitter"
                }
                """;

        String responseBody = mockMvc.perform(post("/api/documents/" + doc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").exists())
                .andExpect(jsonPath("$.type").value("SOCIAL"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        // Verify ground fact and platform constraints
        List<Communication> communications = communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId());
        assertThat(communications).hasSize(1);
        Communication comm = communications.get(0);
        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(comm.getType()).isEqualTo(CommunicationType.SOCIAL);
        assertThat(comm.getBody().length()).isLessThanOrEqualTo(280);
        assertThat(comm.getBody()).contains("Aris Thorne");
        assertThat(comm.getBody()).contains("#DocPilot");
        assertThat(comm.getSubject()).isNull();

        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()))
                .extracting(AuditEvent::getAction).containsExactly(AuditAction.COMMUNICATION_GENERATED);
    }

    @Test
    @DisplayName("F-10: Generating for a not-yet-analyzed document is rejected with 409 and does not change the document")
    void shouldCatchAndReflectFailureWhenDocumentNotAnalyzed() throws Exception {
        Document unanalyzedDoc = documentRepository.save(DomainFixtures.uploadedDocument("raw-pending-doc.pdf"));

        String requestJson = """
                {
                    "type": "EMAIL"
                }
                """;

        // Must fail with error response (not 2xx)
        mockMvc.perform(post("/api/documents/" + unanalyzedDoc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").exists())
                .andExpect(jsonPath("$.message").isNotEmpty());

        // The document keeps its status: analysis can still finish normally (previously it was wrongly marked FAILED)
        Document unchanged = documentRepository.findById(unanalyzedDoc.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(communicationRepository.findByDocument_IdOrderByCreatedAtAsc(unanalyzedDoc.getId())).isEmpty();
    }

    @Test
    @DisplayName("F-10: An AI failure returns 502, is audited, and leaves the document usable for a retry")
    void shouldCatchAndReflectFailureWhenAiModelFails() throws Exception {
        String specificFact = "Failure test fact payload.";
        Document doc = createAndAnalyzeDocument(specificFact);

        // Force AI failure
        doThrow(new RuntimeException("Simulated AI generation failure")).when(chatModel).call(any(Prompt.class));

        String requestJson = """
                {
                    "type": "EMAIL"
                }
                """;

        // 502: the upstream AI provider failed; the message does not leak provider internals
        mockMvc.perform(post("/api/documents/" + doc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("AI Provider Error"))
                .andExpect(jsonPath("$.message").value(containsString("try again")));

        // The document is unchanged and no draft was created
        Document unchanged = documentRepository.findById(doc.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(DocumentStatus.READY);
        assertThat(communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId())).isEmpty();

        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()))
                .extracting(AuditEvent::getAction).containsExactly(AuditAction.COMMUNICATION_GENERATION_FAILED);
    }

    @Test
    @DisplayName("Should retrieve communications for a document via GET endpoints")
    void shouldRetrieveCommunicationsListAndSingle() throws Exception {
        String fact = "Quarterly EBITDA reached a record $18.5M in Q3 2026.";
        Document doc = createAndAnalyzeDocument(fact);

        // Generate an email
        mockMvc.perform(post("/api/v1/documents/" + doc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"EMAIL\"}"))
                .andExpect(status().isCreated());

        // Get list of communications for document
        String listResponse = mockMvc.perform(get("/api/documents/" + doc.getId() + "/communications"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$[0].type").value("EMAIL"))
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(listResponse).contains("EBITDA");

        // Retrieve single communication
        List<Communication> comms = communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId());
        assertThat(comms).isNotEmpty();
        UUID commId = comms.get(0).getId();

        mockMvc.perform(get("/api/communications/" + commId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(commId.toString()))
                .andExpect(jsonPath("$.status").value("DRAFT"));

        mockMvc.perform(get("/api/communications/" + commId + "/revisions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].revisionNumber").value(1))
                .andExpect(jsonPath("$[0].source").value("GENERATED"));

        mockMvc.perform(get("/api/communications/" + UUID.randomUUID()))
                .andExpect(status().isNotFound());
    }
}
