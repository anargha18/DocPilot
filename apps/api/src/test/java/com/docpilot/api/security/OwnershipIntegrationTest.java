package com.docpilot.api.security;

import com.docpilot.api.testsupport.TestUsers;
import com.docpilot.api.testsupport.WithDocPilotUser;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.persistence.UserRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static com.docpilot.api.testsupport.TestUsers.me;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * F-11 object-level authorization (IDOR): another user's documents and communications do not exist for the caller.
 * Every endpoint answers 404, the same as for an unknown id, and nothing is changed. Admins get no implicit access.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithDocPilotUser("owner@docpilot.test")
@Import(PostgresTestDatabase.class)
class OwnershipIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private DocumentAnalysisRepository analysisRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Document document;
    private Communication draft;
    private Communication failed;
    private User intruder;
    private User admin;

    @BeforeEach
    void ownerHasADocumentWithCommunications() {
        intruder = TestUsers.create(userRepository, "intruder@docpilot.test", UserRole.USER);
        admin = TestUsers.create(userRepository, "ops-admin@docpilot.test", UserRole.ADMIN);
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            document = documentRepository.save(DomainFixtures.readyDocument(me(), "owner-only.txt"));
            DocumentAnalysis analysis = DocumentAnalysis.of(document);
            analysis.update("Quarterly results", "context", "Finance", "[\"Revenue up 12%\",\"New office\"]", null);
            analysisRepository.save(analysis);
            draft = communicationRepository.save(DomainFixtures.emailDraft(document));
            Communication c = Communication.request(document, CommunicationType.SOCIAL, null, null, null);
            c.startGeneration();
            c.markGenerationFailed("LLM unavailable");
            failed = communicationRepository.save(c);
        });
    }

    @Test
    @DisplayName("The owner can read and act on their document")
    void ownerHasAccess() throws Exception {
        mockMvc.perform(get("/api/v1/documents/" + document.getId())).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/communications/" + draft.getId())).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/documents/" + document.getId() + "/analysis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").value("Quarterly results"))
                .andExpect(jsonPath("$.category").value("Finance"))
                .andExpect(jsonPath("$.keyFacts[1]").value("New office"));
        mockMvc.perform(get("/api/v1/documents?size=100"))
                .andExpect(jsonPath("$.items[*].id").value(hasItem(document.getId().toString())));
    }

    @Test
    @DisplayName("Another user gets 404 on every document and communication endpoint, and nothing changes")
    void otherUserGets404Everywhere() throws Exception {
        assertEveryEndpointIs404For(intruder);
    }

    @Test
    @DisplayName("Admins have no implicit access to users' documents (least privilege)")
    void adminGets404Too() throws Exception {
        assertEveryEndpointIs404For(admin);
    }

    @Test
    @DisplayName("Lists only contain the caller's own documents")
    void listIsScopedToTheCaller() throws Exception {
        mockMvc.perform(get("/api/v1/documents?size=100").with(TestUsers.as(intruder)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    private void assertEveryEndpointIs404For(User other) throws Exception {
        String doc = "/api/v1/documents/" + document.getId();
        String comm = "/api/v1/communications/" + draft.getId();
        List<MockHttpServletRequestBuilder> requests = List.of(
                get(doc),
                get(doc + "/activities"),
                get(doc + "/analysis"),
                get(doc + "/communications"),
                get(doc + "/events").accept(MediaType.TEXT_EVENT_STREAM),
                post(doc + "/communications").contentType(MediaType.APPLICATION_JSON).content("{\"type\":\"EMAIL\"}"),
                get(comm),
                get(comm + "/revisions"),
                patch(comm).contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"hijacked\"}"),
                post(comm + "/approve"),
                post(comm + "/reject"),
                post("/api/v1/communications/" + failed.getId() + "/retry"));
        for (MockHttpServletRequestBuilder request : requests) {
            mockMvc.perform(request.with(TestUsers.as(other)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.status").value(404));
        }

        Communication unchanged = communicationRepository.findById(draft.getId()).orElseThrow();
        assertThat(unchanged.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(unchanged.getEditCount()).isZero();
        assertThat(communicationRepository.findById(failed.getId()).orElseThrow().getStatus())
                .isEqualTo(CommunicationStatus.GENERATION_FAILED);
        assertThat(communicationRepository.findByDocument_IdOrderByCreatedAtAsc(document.getId())).hasSize(2);
    }
}
