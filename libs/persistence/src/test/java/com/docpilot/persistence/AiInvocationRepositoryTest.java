package com.docpilot.persistence;

import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import com.docpilot.domain.Communication;
import com.docpilot.domain.Document;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** V11: ai_invocations, roll-ups, constraints, cascade; communication citations stored as JSONB. */
@Transactional
class AiInvocationRepositoryTest extends PostgresIntegrationTest {

    @Autowired
    private AiInvocationRepository repository;
    @Autowired
    private DocumentRepository documentRepository;
    @Autowired
    private CommunicationRepository communicationRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void usageIsRolledUpPerOperationAndModel() {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("usage.txt"));
        Instant since = Instant.now().minusSeconds(60);
        repository.save(AiInvocation.succeeded(AiOperation.ANALYSIS_SECTION, "s.v1@a", "m", doc.getId(), null,
                100, 10, 200, new BigDecimal("0.001"), null));
        repository.save(AiInvocation.succeeded(AiOperation.ANALYSIS_SECTION, "s.v1@a", "m", doc.getId(), null,
                300, 30, 400, new BigDecimal("0.002"), null));
        repository.save(AiInvocation.failed(AiOperation.ANALYSIS_SECTION, "s.v1@a", "m", doc.getId(), null, 50,
                "boom", null));
        repository.save(AiInvocation.succeeded(AiOperation.ANALYSIS_MERGE, "m.v1@b", "m", doc.getId(), null,
                50, 20, 100, null, null));
        repository.flush();

        List<AiInvocationRepository.UsageRow> rows = repository.usageSince(since);
        AiInvocationRepository.UsageRow section = rows.stream()
                .filter(r -> r.operation() == AiOperation.ANALYSIS_SECTION).findFirst().orElseThrow();
        assertThat(section.calls()).isEqualTo(3);
        assertThat(section.failures()).isEqualTo(1);
        assertThat(section.tokensIn()).isEqualTo(400);
        assertThat(section.costUsd()).isEqualByComparingTo("0.003");
        assertThat(section.avgLatencyMs()).isEqualTo(650.0 / 3, org.assertj.core.data.Offset.offset(0.01));
        assertThat(rows).filteredOn(r -> r.operation() == AiOperation.ANALYSIS_MERGE)
                .singleElement().satisfies(r -> assertThat(r.costUsd()).isNull());

        assertThat(repository.recentFailures(since, PageRequest.of(0, 5))).extracting(AiInvocation::getError)
                .containsExactly("boom");
        assertThat(repository.findByDocumentIdOrderByCreatedAtAsc(doc.getId())).hasSize(4);
    }

    @Test
    void constraintsRejectUnknownOperations() {
        assertThatThrownBy(() -> jdbcTemplate.update("INSERT INTO ai_invocations (id, operation, prompt_version, "
                + "outcome, latency_ms) VALUES (gen_random_uuid(), 'TRANSLATION', 'p', 'SUCCEEDED', 1)"))
                .hasMessageContaining("chk_ai_invocations_operation");
    }

    @Test
    void constraintsRejectNegativeTokens() {
        assertThatThrownBy(() -> jdbcTemplate.update("INSERT INTO ai_invocations (id, operation, prompt_version, "
                + "outcome, latency_ms, tokens_in) VALUES (gen_random_uuid(), 'ANALYSIS', 'p', 'SUCCEEDED', 1, -1)"))
                .hasMessageContaining("chk_ai_invocations_tokens");
    }

    @Test
    void rowsAreDeletedWithTheirDocument() {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("cascade.txt"));
        repository.saveAndFlush(AiInvocation.succeeded(AiOperation.ANALYSIS, "a.v1@a", "m", doc.getId(), null,
                1, 1, 1, null, null));
        jdbcTemplate.update("DELETE FROM documents WHERE id = ?", doc.getId());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM ai_invocations WHERE document_id = ?",
                Integer.class, doc.getId())).isZero();
    }

    @Test
    void citationsAndSimulatedFlagRoundTrip() {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("draft.txt"));
        Communication c = Communication.request(doc, com.docpilot.domain.CommunicationType.SOCIAL, null, null, null);
        c.startGeneration();
        c.completeGeneration(null, "Post", "m", "social.v1@a",
                "[{\"sourceId\":\"S1\",\"chunkIndex\":0,\"quote\":\"q\",\"verified\":true}]");
        Communication saved = communicationRepository.saveAndFlush(c);

        assertThat(jdbcTemplate.queryForObject("SELECT citations->0->>'sourceId' FROM communications WHERE id = ?",
                String.class, saved.getId())).isEqualTo("S1");
        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE communications SET citations = '{}'::jsonb WHERE id = ?",
                saved.getId())).hasMessageContaining("chk_communications_citations");
    }
}
