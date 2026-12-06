package com.docpilot.api.controller;

import com.docpilot.api.testsupport.WithDocPilotUser;
import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import com.docpilot.domain.AiProvenance;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.UserRole;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.AiInvocationRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;

import static com.docpilot.api.testsupport.TestUsers.me;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Phase 7 (F-19, F-20): provenance, citations and simulated deliveries in the API; AI usage for admins. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
class AiTransparencyIntegrationTest {

    private static final String PROMPT = "email.v1@0123456789ab";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private DocumentRepository documentRepository;
    @Autowired
    private DocumentAnalysisRepository analysisRepository;
    @Autowired
    private CommunicationRepository communicationRepository;
    @Autowired
    private AiInvocationRepository invocationRepository;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private Document document;
    private Communication post;

    /** Runs as the test method's user (Spring Security sets the context before {@code @BeforeEach}). */
    @BeforeEach
    void seed() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            document = documentRepository.save(DomainFixtures.readyDocument(me(), "plan.txt"));
            DocumentAnalysis analysis = DocumentAnalysis.of(document);
            analysis.update("Plan for 2027", "Annual plan", "REPORT", "[\"Revenue up 18%\"]", null);
            analysis.recordProvenance(new AiProvenance("model-x", "analysis-section.v1@aaa+analysis-merge.v1@bbb",
                    9000, 700, 4200, new BigDecimal("0.004700")), "MAP_REDUCE", 3);
            analysisRepository.save(analysis);

            Communication c = Communication.request(document, CommunicationType.SOCIAL, null, null, "corr");
            c.startGeneration();
            c.completeGeneration(null, "Revenue up 18% #DocPilot", "model-x", PROMPT,
                    "[{\"sourceId\":\"S2\",\"chunkIndex\":1,\"quote\":\"Revenue grew 18%\",\"verified\":true}]");
            c.approve(Instant.now(), me());
            c.startSending();
            c.markSent("X", "simulated-123", true, Instant.now());
            post = communicationRepository.save(c);
        });
        invocationRepository.save(AiInvocation.succeeded(AiOperation.EMAIL_GENERATION, PROMPT, "model-x",
                document.getId(), null, 1000, 200, 900, new BigDecimal("0.000800"), "corr"));
        invocationRepository.save(AiInvocation.succeeded(AiOperation.EMAIL_GENERATION, PROMPT, "model-x",
                document.getId(), null, 3000, 400, 1100, new BigDecimal("0.001200"), "corr"));
        invocationRepository.save(AiInvocation.failed(AiOperation.ANALYSIS, "analysis.v1@ccc", "model-x",
                document.getId(), null, 30_000, "IllegalStateException: 429 Too Many Requests", "corr"));
    }

    @Test
    @WithDocPilotUser("ai-owner@docpilot.test")
    @DisplayName("Analysis shows model, prompt version, strategy and cost; drafts show citations and the simulator label")
    void provenanceAndCitations() throws Exception {
        mockMvc.perform(get("/api/v1/documents/" + document.getId() + "/analysis"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provenance.model").value("model-x"))
                .andExpect(jsonPath("$.provenance.strategy").value("MAP_REDUCE"))
                .andExpect(jsonPath("$.provenance.sectionCount").value(3))
                .andExpect(jsonPath("$.provenance.tokensIn").value(9000))
                .andExpect(jsonPath("$.provenance.costUsd").value(0.0047));

        mockMvc.perform(get("/api/v1/communications/" + post.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deliverySimulated").value(true))
                .andExpect(jsonPath("$.externalId").value("simulated-123"))
                .andExpect(jsonPath("$.promptVersion").value(PROMPT))
                .andExpect(jsonPath("$.citations[0].sourceId").value("S2"))
                .andExpect(jsonPath("$.citations[0].chunkIndex").value(1))
                .andExpect(jsonPath("$.citations[0].verified").value(true));
    }

    @Test
    @WithDocPilotUser(value = "ai-admin@docpilot.test", role = UserRole.ADMIN)
    @DisplayName("Admins see totals per operation and model, cost and recent failures")
    void adminSeesUsage() throws Exception {
        mockMvc.perform(get("/api/v1/admin/ai-usage?days=1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCalls", greaterThanOrEqualTo(3)))
                .andExpect(jsonPath("$.failedCalls", greaterThanOrEqualTo(1)))
                .andExpect(jsonPath("$.byOperation[?(@.operation=='EMAIL_GENERATION' && @.model=='model-x')].tokensIn",
                        hasItem(greaterThanOrEqualTo(4000))))
                .andExpect(jsonPath("$.recentFailures[*].error", hasItem("IllegalStateException: 429 Too Many Requests")));
    }

    @Test
    @WithDocPilotUser("ai-owner@docpilot.test")
    @DisplayName("Regular users cannot see AI usage (403)")
    void usersCannotSeeUsage() throws Exception {
        mockMvc.perform(get("/api/v1/admin/ai-usage")).andExpect(status().isForbidden());
    }
}
