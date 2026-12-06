package com.docpilot.api.controller;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationRevision;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.InvalidStateTransitionException;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.domain.RevisionSource;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.CommunicationRevisionRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import com.docpilot.api.testsupport.TestUsers;
import com.docpilot.api.testsupport.WithDocPilotUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;

import static com.docpilot.api.testsupport.TestUsers.me;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithDocPilotUser
@Import(PostgresTestDatabase.class)
class CommunicationReviewIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private CommunicationRevisionRepository revisionRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AuditTrail auditTrail;

    @Autowired
    private PlatformTransactionManager transactionManager;

    /** A READY document with its analysis, a generated draft and the audit trail the pipeline would have written. */
    private Communication createDraft(CommunicationType type) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Document document = documentRepository.save(DomainFixtures.readyDocument(me(), "q3-financial-report.pdf"));
            DocumentAnalysis analysis = DocumentAnalysis.of(document);
            analysis.update("Company achieved $50M gross revenue in Q3, up 22% YoY.",
                    "Q3 Financial performance summary with gross revenue $50M.", "FINANCIAL", "[]", null);
            documentAnalysisRepository.save(analysis);
            auditTrail.document(document, AuditAction.DOCUMENT_UPLOADED, "Uploaded q3-financial-report.pdf", null);
            auditTrail.document(document, AuditAction.DOCUMENT_ANALYZED, "Document analyzed: category FINANCIAL", null);

            Communication comm = communicationRepository.save(type == CommunicationType.EMAIL
                    ? Communication.draft(document, type, "Q3 Financial Results",
                            "We are delighted to report $50M in revenue.", null)
                    : Communication.draft(document, type, null, "Q3 revenue hit $50M! #DocPilot", null));
            auditTrail.communication(comm, AuditAction.COMMUNICATION_GENERATED, "Generated " + type + " draft",
                    Map.of("type", type));
            return comm;
        });
    }

    @Test
    @DisplayName("GET /api/communications/{id} returns the draft with structured subject and body")
    void shouldGetCommunicationDraft() throws Exception {
        Communication comm = createDraft(CommunicationType.EMAIL);

        mockMvc.perform(get("/api/v1/communications/" + comm.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(comm.getId().toString()))
                .andExpect(jsonPath("$.documentId").value(comm.getDocumentId().toString()))
                .andExpect(jsonPath("$.type").value("EMAIL"))
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.subject").value("Q3 Financial Results"))
                .andExpect(jsonPath("$.body").value(containsString("$50M")))
                .andExpect(jsonPath("$.editCount").value(0));
    }

    @Test
    @DisplayName("DOD 1: Single edit succeeds, but a second edit attempt is rejected with a clear error and not silently overwritten")
    void shouldAllowSingleEditAndRejectSecondEditAttempt() throws Exception {
        Communication comm = createDraft(CommunicationType.EMAIL);

        // 1. First edit (legacy format: subject as a leading line) succeeds and keeps the draft reviewable
        mockMvc.perform(patch("/api/v1/communications/" + comm.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"editedContent": "Subject: Q3 Financial Milestone - $50M Reached\\n\\nTeam, our Q3 revenue crossed $50M with 22% YoY growth."}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.editCount").value(1))
                .andExpect(jsonPath("$.subject").value("Q3 Financial Milestone - $50M Reached"))
                .andExpect(jsonPath("$.body").value(containsString("22% YoY growth")));

        List<CommunicationRevision> revisions = revisionRepository.findByCommunicationIdOrderByRevisionNumberAsc(comm.getId());
        assertThat(revisions).extracting(CommunicationRevision::getSource)
                .containsExactly(RevisionSource.GENERATED, RevisionSource.USER_EDIT);
        assertThat(revisions.get(0).getSubject()).isEqualTo("Q3 Financial Results"); // the original is kept
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId()))
                .extracting(AuditEvent::getAction).contains(AuditAction.COMMUNICATION_EDITED);

        // 2. Second edit attempt MUST be rejected with a clear error
        mockMvc.perform(patch("/api/v1/communications/" + comm.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\": \"Malicious Overwrite\", \"body\": \"This should be blocked.\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("Invalid State"))
                .andExpect(jsonPath("$.message").value(containsString("already been edited once")));

        Communication afterSecondAttempt = communicationRepository.findById(comm.getId()).orElseThrow();
        assertThat(afterSecondAttempt.getEditCount()).isEqualTo(1);
        assertThat(afterSecondAttempt.getSubject()).isEqualTo("Q3 Financial Milestone - $50M Reached");
        assertThat(afterSecondAttempt.getBody()).doesNotContain("blocked");
        assertThat(revisionRepository.findByCommunicationIdOrderByRevisionNumberAsc(comm.getId())).hasSize(2);
    }

    @Test
    @DisplayName("POST /approve moves the communication to APPROVED, audits it, emits content.approved; the document stays READY")
    void shouldApproveCommunicationAndEmitContentApproved() throws Exception {
        Communication comm = createDraft(CommunicationType.EMAIL);

        mockMvc.perform(patch("/api/v1/communications/" + comm.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\": \"Approved Q3 Communication\", \"body\": \"Final validated body.\"}"))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/communications/" + comm.getId() + "/approve"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approvedAt").isNotEmpty());

        assertThat(communicationRepository.findById(comm.getId()).orElseThrow().getStatus())
                .isEqualTo(CommunicationStatus.APPROVED);
        assertThat(documentRepository.findById(comm.getDocumentId()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.READY);
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId()))
                .filteredOn(e -> e.getAction() == AuditAction.COMMUNICATION_APPROVED)
                .singleElement()
                .satisfies(e -> assertThat(e.getActor()).isEqualTo(TestUsers.DEFAULT_EMAIL));

        List<OutboxEvent> outboxEvents = outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", comm.getId().toString());
        assertThat(outboxEvents).anyMatch(e -> KafkaTopics.COMMUNICATION_APPROVED.equals(e.getEventType())
                && e.getPayload().contains(comm.getId().toString())
                && e.getPayload().contains("Approved Q3 Communication")
                && e.getPayload().contains("Final validated body.")
                && e.getPayload().contains("APPROVED"));

        // Edits and a second approval are blocked after approval
        mockMvc.perform(patch("/api/v1/communications/" + comm.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\": \"Post-approval edit attempt\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/communications/" + comm.getId() + "/approve"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("already been approved")));
    }

    @Test
    @DisplayName("POST /reject moves the communication to REJECTED and emits nothing; the user can generate another draft")
    void shouldRejectCommunicationAndAllowAnotherDraft() throws Exception {
        Communication comm = createDraft(CommunicationType.EMAIL);
        outboxEventRepository.deleteAll();

        mockMvc.perform(post("/api/v1/communications/" + comm.getId() + "/reject"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));

        assertThat(communicationRepository.findById(comm.getId()).orElseThrow().getStatus())
                .isEqualTo(CommunicationStatus.REJECTED);
        assertThat(documentRepository.findById(comm.getDocumentId()).orElseThrow().getStatus())
                .isEqualTo(DocumentStatus.READY);
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId()))
                .extracting(AuditEvent::getAction).contains(AuditAction.COMMUNICATION_REJECTED);
        assertThat(outboxEventRepository.findAll()).isEmpty();

        // The document is still READY, so another draft (either channel) can be generated
        mockMvc.perform(post("/api/v1/documents/" + comm.getDocumentId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"SOCIAL\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.type").value("SOCIAL"))
                .andExpect(jsonPath("$.status").value("REQUESTED"));
    }

    @Test
    @DisplayName("DOD 2: Only APPROVED communications can enter delivery; a DRAFT cannot be claimed for sending")
    void shouldBlockDraftCommunicationFromReachingDelivery() throws Exception {
        Communication draft = createDraft(CommunicationType.EMAIL);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> tx.executeWithoutResult(status ->
                communicationRepository.findById(draft.getId()).orElseThrow().startSending()))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("DRAFT");

        mockMvc.perform(post("/api/v1/communications/" + draft.getId() + "/approve")).andExpect(status().isOk());

        tx.executeWithoutResult(status -> communicationRepository.findById(draft.getId()).orElseThrow().startSending());
        assertThat(communicationRepository.findById(draft.getId()).orElseThrow().getStatus())
                .isEqualTo(CommunicationStatus.SENDING);
    }

    @Test
    @DisplayName("DOD 3: Activity history for a document shows the full generate/edit/approve trail with actors")
    void shouldShowFullActivityTrailForDocument() throws Exception {
        Communication comm = createDraft(CommunicationType.EMAIL);

        mockMvc.perform(patch("/api/v1/communications/" + comm.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"editedContent\": \"Subject: Edited Trail Test\\n\\nEdited body.\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/communications/" + comm.getId() + "/approve"))
                .andExpect(status().isOk());

        List<AuditEvent> trail = auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId());
        assertThat(trail).extracting(AuditEvent::getAction).containsExactly(
                AuditAction.DOCUMENT_UPLOADED,
                AuditAction.DOCUMENT_ANALYZED,
                AuditAction.COMMUNICATION_GENERATED,
                AuditAction.COMMUNICATION_EDITED,
                AuditAction.COMMUNICATION_APPROVED);

        mockMvc.perform(get("/api/v1/documents/" + comm.getDocumentId() + "/activities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(trail.size()))
                .andExpect(jsonPath("$[3].action").value("COMMUNICATION_EDITED"))
                .andExpect(jsonPath("$[3].entityType").value("COMMUNICATION"))
                .andExpect(jsonPath("$[3].entityId").value(comm.getId().toString()))
                .andExpect(jsonPath("$[3].actor").value(TestUsers.DEFAULT_EMAIL))
                .andExpect(jsonPath("$[4].action").value("COMMUNICATION_APPROVED"));
    }
}
