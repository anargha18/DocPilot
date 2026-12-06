package com.docpilot.worker.consumer;

import com.docpilot.ai.mock.MockChatModel;
import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AiInvocationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import com.docpilot.storage.StorageService;
import com.docpilot.storage.testsupport.S3TestContainer;
import com.docpilot.worker.service.DocumentTextExtractor;
import com.docpilot.worker.support.KafkaTestRecords;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.ObjectMapper;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Phase 7 (F-19): large documents are map-reduced with provenance and one {@code ai_invocations} row per call;
 * documents over the limit fail permanently: one attempt, no embedding, no model call, straight to the DLQ.
 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "docpilot.outbox.relay.enabled=false",
        "docpilot.analysis-consumer.enabled=true",
        "docpilot.ai.mock=true",
        "spring.ai.vectorstore.type=simple",
        "docpilot.ai.analysis.single-pass-max-tokens=400",
        "docpilot.ai.analysis.section-tokens=250",
        "docpilot.ai.analysis.max-input-tokens=6000",
        "docpilot.ai.analysis.map-concurrency=2",
        "docpilot.kafka.retry.initial-interval-ms=100",
        "docpilot.kafka.retry.max-attempts=3",
        "docpilot.kafka.retry.multiplier=1.2",
        "docpilot.kafka.retry.max-interval-ms=300"
})
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(partitions = 1, topics = {KafkaTopics.DOCUMENT_UPLOADED, KafkaTopics.DOCUMENT_UPLOADED + KafkaTopics.DLQ_SUFFIX})
@Import({PostgresTestDatabase.class, S3TestContainer.class})
class LargeDocumentAnalysisIntegrationTest {

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;
    @Autowired
    private DocumentRepository documentRepository;
    @Autowired
    private DocumentAnalysisRepository analysisRepository;
    @Autowired
    private AiInvocationRepository invocationRepository;
    @Autowired
    private StorageService storageService;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private DummyDlqConsumer dlqConsumer;

    @MockitoSpyBean
    private DocumentTextExtractor textExtractor;

    @MockitoSpyBean
    private VectorStore vectorStore;

    private UUID upload(String filename, String text) throws Exception {
        String key = storageService.upload(filename, text.getBytes(StandardCharsets.UTF_8), "text/plain");
        Document doc = documentRepository.save(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, filename, key,
                "text/plain", (long) text.length(), null, null));
        UUID eventId = UUID.randomUUID();
        DocumentUploadedEvent event = DocumentUploadedEvent.builder().documentId(doc.getId()).filename(filename)
                .storageKey(key).contentType("text/plain").fileSize(doc.getFileSize()).eventId(eventId).build();
        ProducerRecord<Object, Object> record = new ProducerRecord<>(KafkaTopics.DOCUMENT_UPLOADED,
                doc.getId().toString(), objectMapper.writeValueAsString(event));
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);
        return doc.getId();
    }

    private static String chapters(int count) {
        return IntStream.rangeClosed(1, count)
                .mapToObj(i -> "Chapter " + i + " covers the regional rollout. Region " + i + " receives a budget of "
                        + (i * 1000) + " EUR in 2027. " + "The team reviewed context and dependencies carefully. ".repeat(6))
                .collect(Collectors.joining("\n\n"));
    }

    @Test
    @DisplayName("A document above the single-pass budget is map-reduced; provenance and per-call usage are stored")
    void largeDocumentIsMapReduced() throws Exception {
        UUID docId = upload("regional-plan.txt", chapters(14));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(documentRepository.findById(docId).orElseThrow().getStatus()).isEqualTo(DocumentStatus.READY));

        DocumentAnalysis analysis = analysisRepository.findByDocumentId(docId).orElseThrow();
        assertThat(analysis.getStrategy()).isEqualTo("MAP_REDUCE");
        assertThat(analysis.getSectionCount()).isGreaterThan(1);
        assertThat(analysis.getModel()).isEqualTo(MockChatModel.MODEL);
        assertThat(analysis.getPromptVersion()).contains("analysis-section.v1@", "analysis-merge.v1@");
        assertThat(analysis.getCostUsd()).isEqualByComparingTo("0");
        assertThat(analysis.getKeyFactsJson()).contains("EUR");

        List<AiInvocation> calls = invocationRepository.findByDocumentIdOrderByCreatedAtAsc(docId);
        assertThat(calls).allMatch(c -> c.getOutcome() == AiInvocation.Outcome.SUCCEEDED);
        assertThat(calls.stream().filter(c -> c.getOperation() == AiOperation.ANALYSIS_SECTION).count())
                .isEqualTo(analysis.getSectionCount().longValue());
        assertThat(calls).anyMatch(c -> c.getOperation() == AiOperation.ANALYSIS_MERGE);
        assertThat(calls.stream().mapToInt(AiInvocation::getTokensIn).sum()).isEqualTo(analysis.getTokensIn());
    }

    @Test
    @DisplayName("A small document is one call (SINGLE_PASS)")
    void smallDocumentIsSinglePass() throws Exception {
        UUID docId = upload("memo.txt", "Memo to all staff: the office closes on 24 December. Reopening is on 2 January.");

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
                assertThat(documentRepository.findById(docId).orElseThrow().getStatus()).isEqualTo(DocumentStatus.READY));
        DocumentAnalysis analysis = analysisRepository.findByDocumentId(docId).orElseThrow();
        assertThat(analysis.getStrategy()).isEqualTo("SINGLE_PASS");
        assertThat(analysis.getSectionCount()).isEqualTo(1);
        assertThat(invocationRepository.findByDocumentIdOrderByCreatedAtAsc(docId))
                .extracting(AiInvocation::getOperation).containsExactly(AiOperation.ANALYSIS);
    }

    @Test
    @DisplayName("A document over max-input-tokens fails once (no retry, no embedding, no model call) and is dead-lettered")
    void tooLargeDocumentFailsPermanently() throws Exception {
        UUID docId = upload("encyclopedia.txt", chapters(120));

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(dlqConsumer.getReceivedDlqRecords())
                .anyMatch(r -> docId.toString().equals(r.key())));

        Document doc = documentRepository.findById(docId).orElseThrow();
        assertThat(doc.getStatus()).isEqualTo(DocumentStatus.FAILED);
        assertThat(doc.getFailureReason()).contains("DocumentTooLargeException", "limit 6000");
        verify(textExtractor, times(1)).extractText(any(InputStream.class));
        verify(vectorStore, never()).add(any());
        assertThat(invocationRepository.findByDocumentIdOrderByCreatedAtAsc(docId)).isEmpty();
    }
}
