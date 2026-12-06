package com.docpilot.domain;

import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Phase 7: provenance of generated text and analyses, simulated deliveries, AI invocation rows. */
class AiProvenanceTest {

    private final Document document = DomainFixtures.readyDocument();

    @Test
    void generatedDraftKeepsModelPromptVersionAndCitations() {
        Communication c = Communication.request(document, CommunicationType.EMAIL, null, null, "corr");
        c.startGeneration();
        c.completeGeneration("Subject", "Body", "model-x", "email.v1@abc", "[{\"sourceId\":\"S1\"}]");

        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(c.getModel()).isEqualTo("model-x");
        assertThat(c.getPromptVersion()).isEqualTo("email.v1@abc");
        assertThat(c.getCitationsJson()).contains("S1");

        c.edit(null, "Edited body");
        assertThat(c.getCitationsJson()).as("citations describe the generated revision").contains("S1");
        assertThat(c.getModel()).isEqualTo("model-x");
    }

    @Test
    void legacyCompletionHasNoCitations() {
        Communication c = DomainFixtures.emailDraft(document);
        assertThat(c.getCitationsJson()).isEqualTo("[]");
        assertThat(c.getModel()).isNull();
    }

    @Test
    void simulatedDeliveryIsLabelled() {
        Communication sending = DomainFixtures.sending(DomainFixtures.socialDraft(document));
        sending.markSent("X", "simulated-1", true, Instant.now());
        assertThat(sending.isDeliverySimulated()).isTrue();

        Communication real = DomainFixtures.sent(DomainFixtures.emailDraft(document));
        assertThat(real.isDeliverySimulated()).isFalse();
    }

    @Test
    void analysisRecordsProvenance() {
        DocumentAnalysis analysis = DocumentAnalysis.of(document);
        analysis.update("Summary", "Context", "REPORT", "[]", null);
        analysis.recordProvenance(new AiProvenance("model-x", "analysis.v1@abc", 1200, 300, 900,
                new BigDecimal("0.000123")), "SINGLE_PASS", 1);

        assertThat(analysis.getModel()).isEqualTo("model-x");
        assertThat(analysis.getStrategy()).isEqualTo("SINGLE_PASS");
        assertThat(analysis.getSectionCount()).isEqualTo(1);
        assertThat(analysis.getTokensIn()).isEqualTo(1200);
        assertThat(analysis.getCostUsd()).isEqualByComparingTo("0.000123");
    }

    @Test
    void invocationsCapErrorsAndClampLatency() {
        AiInvocation failed = AiInvocation.failed(AiOperation.ANALYSIS, "analysis.v1@abc", null, null, null, -5,
                "x".repeat(5000), null);
        assertThat(failed.getOutcome()).isEqualTo(AiInvocation.Outcome.FAILED);
        assertThat(failed.getError()).hasSize(2000);
        assertThat(failed.getLatencyMs()).isZero();
        assertThatThrownBy(() -> AiInvocation.succeeded(null, "p", "m", null, null, 1, 1, 1, null, null))
                .isInstanceOf(NullPointerException.class);
    }
}
