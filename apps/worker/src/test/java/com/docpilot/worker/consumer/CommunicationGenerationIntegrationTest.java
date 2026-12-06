package com.docpilot.worker.consumer;

import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import com.docpilot.domain.AuditAction;
import com.docpilot.persistence.AiInvocationRepository;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.messaging.event.CommunicationRequestedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.ai.DocumentEmbeddingService;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

/**
 * F-05: generation runs in the worker. A {@code communication.requested} record produces a grounded draft; an AI
 * failure leaves {@code GENERATION_FAILED} after the Kafka retries and never touches the document.
 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "docpilot.outbox.relay.enabled=false",
        "docpilot.analysis-consumer.enabled=false",
        "docpilot.email-consumer.enabled=false",
        "docpilot.social-consumer.enabled=false",
        "docpilot.generation-consumer.enabled=true",
        "docpilot.ai.mock=true",
        "spring.ai.vectorstore.type=simple",
        "docpilot.kafka.retry.initial-interval-ms=100",
        "docpilot.kafka.retry.max-attempts=2",
        "docpilot.kafka.retry.multiplier=1.2",
        "docpilot.kafka.retry.max-interval-ms=300"
})
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(partitions = 1, topics = {
        KafkaTopics.COMMUNICATION_REQUESTED,
        KafkaTopics.COMMUNICATION_REQUESTED + KafkaTopics.DLQ_SUFFIX
})
@Import(PostgresTestDatabase.class)
class CommunicationGenerationIntegrationTest {

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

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

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ObjectMapper objectMapper;

    /** Spy on the mock AI bean so a test can inject model failures (reset after each test). */
    @Autowired
    private AiInvocationRepository aiInvocationRepository;

    @MockitoSpyBean(name = "chatModel")
    private ChatModel chatModel;

    private Communication requestFor(String specificFact, CommunicationType type) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            Document document = documentRepository.save(DomainFixtures.readyDocument("project-manifest.txt"));
            documentEmbeddingService.replaceChunks(document.getId(), document.getFilename(), """
                    DocPilot Project Manifest & Technical Specification
                    Category: TECHNICAL
                    Key Fact: %s
                    Operational guidelines mandate strict protocol verification prior to external delivery.
                    """.formatted(specificFact));
            DocumentAnalysis analysis = DocumentAnalysis.of(document);
            analysis.update("Technical specification detailing quantum telemetry research.",
                    "High-security research and deployment guidelines.", "TECHNICAL", "[]", null);
            documentAnalysisRepository.save(analysis);
            return communicationRepository.save(Communication.request(document, type, null, "X/Twitter", "corr-gen"));
        });
    }

    private void publishRequested(Communication comm) throws Exception {
        UUID eventId = UUID.randomUUID();
        CommunicationRequestedEvent event = CommunicationRequestedEvent.builder()
                .eventId(eventId)
                .documentId(comm.getDocumentId())
                .communicationId(comm.getId())
                .correlationId("corr-gen")
                .type(comm.getType())
                .status(CommunicationStatus.REQUESTED)
                .requestedAt(Instant.now())
                .build();
        ProducerRecord<Object, Object> record = new ProducerRecord<>(KafkaTopics.COMMUNICATION_REQUESTED,
                comm.getId().toString(), objectMapper.writeValueAsString(event));
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(record).get(5, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("A requested EMAIL becomes a DRAFT grounded in the document's chunks, with audit and communication.generated")
    void generatesGroundedEmail() throws Exception {
        String fact = "Project Chimera operates exclusively on helium-3 fuel cells with serial H3-9982-QX.";
        Communication comm = requestFor(fact, CommunicationType.EMAIL);

        publishRequested(comm);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(communicationRepository.findById(comm.getId()).orElseThrow().getStatus())
                        .isEqualTo(CommunicationStatus.DRAFT));
        Communication draft = communicationRepository.findById(comm.getId()).orElseThrow();
        assertThat(draft.getSubject()).isNotBlank();
        assertThat(draft.getBody()).contains("H3-9982-QX").doesNotContain("Subject:");
        assertThat(draft.getGenerationAttempts()).isEqualTo(1);
        // Phase 7: provenance and citations of the generated text; one ai_invocations row for the call
        assertThat(draft.getModel()).isEqualTo("docpilot-mock");
        assertThat(draft.getPromptVersion()).matches("email\\.v1@[0-9a-f]{12}");
        var citations = objectMapper.readTree(draft.getCitationsJson());
        assertThat(citations).isNotEmpty().allSatisfy(c -> {
            assertThat(c.get("sourceId").asString()).isEqualTo("S1");
            assertThat(c.get("verified").asBoolean()).isTrue();
        });
        assertThat(draft.getCitationsJson()).contains("H3-9982-QX");
        assertThat(aiInvocationRepository.findByCommunicationIdOrderByCreatedAtAsc(comm.getId()))
                .singleElement().satisfies(call -> {
                    assertThat(call.getOperation()).isEqualTo(AiOperation.EMAIL_GENERATION);
                    assertThat(call.getOutcome()).isEqualTo(AiInvocation.Outcome.SUCCEEDED);
                    assertThat(call.getTokensIn()).isPositive();
                    assertThat(call.getDocumentId()).isEqualTo(comm.getDocumentId());
                });

        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId()))
                .extracting(AuditEvent::getAction).containsExactly(AuditAction.COMMUNICATION_GENERATED);
        assertThat(outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", comm.getId().toString()))
                .extracting(OutboxEvent::getEventType).containsExactly(KafkaTopics.COMMUNICATION_GENERATED);
    }

    @Test
    @DisplayName("A requested SOCIAL post fits 280 characters and is grounded")
    void generatesGroundedSocialPost() throws Exception {
        Communication comm = requestFor("Project Neptune budget is exactly $42,133,700, approved by Dr. Aris Thorne.",
                CommunicationType.SOCIAL);

        publishRequested(comm);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(communicationRepository.findById(comm.getId()).orElseThrow().getStatus())
                        .isEqualTo(CommunicationStatus.DRAFT));
        Communication draft = communicationRepository.findById(comm.getId()).orElseThrow();
        assertThat(draft.getBody()).hasSizeLessThanOrEqualTo(280).contains("Aris Thorne");
        assertThat(draft.getSubject()).isNull();
    }

    @Test
    @DisplayName("An AI failure is retried by Kafka, then the communication stays GENERATION_FAILED; the document is untouched")
    void aiFailureEndsInGenerationFailed() throws Exception {
        Communication comm = requestFor("Failure test fact.", CommunicationType.EMAIL);
        doThrow(new RuntimeException("Simulated AI generation failure")).when(chatModel).call(any(Prompt.class));

        publishRequested(comm);

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(
                outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", comm.getId().toString()))
                .filteredOn(e -> KafkaTopics.COMMUNICATION_GENERATION_FAILED.equals(e.getEventType()))
                .hasSize(2)); // max-attempts=2
        Communication failed = communicationRepository.findById(comm.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(CommunicationStatus.GENERATION_FAILED);
        assertThat(failed.getFailureReason()).contains("Simulated AI generation failure");
        assertThat(failed.getGenerationAttempts()).isEqualTo(2);
        assertThat(failed.getBody()).isNull();
        assertThat(documentRepository.findById(comm.getDocumentId()).orElseThrow().isReady()).isTrue();
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(comm.getDocumentId()))
                .extracting(AuditEvent::getAction)
                .containsOnly(AuditAction.COMMUNICATION_GENERATION_FAILED);
    }
}
