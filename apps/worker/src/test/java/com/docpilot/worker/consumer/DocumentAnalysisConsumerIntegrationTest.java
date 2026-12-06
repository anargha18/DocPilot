package com.docpilot.worker.consumer;

import com.docpilot.worker.support.KafkaTestRecords;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.messaging.idempotency.ProcessedEventRepository;
import com.docpilot.storage.StorageService;
import tools.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.docpilot.storage.testsupport.S3TestContainer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "docpilot.outbox.relay.enabled=false",
        "docpilot.dummy-consumer.enabled=false",
        "docpilot.analysis-consumer.enabled=true",
        "docpilot.ai.mock=true",
        "spring.ai.vectorstore.type=simple",
        "docpilot.kafka.retry.initial-interval-ms=100",
        "docpilot.kafka.retry.max-attempts=3",
        "docpilot.kafka.retry.multiplier=1.2",
        "docpilot.kafka.retry.max-interval-ms=300"
})
@ActiveProfiles("test")
@DirtiesContext
@EmbeddedKafka(
        partitions = 1,
        topics = {
                KafkaTopics.DOCUMENT_UPLOADED,
                KafkaTopics.DOCUMENT_UPLOADED + KafkaTopics.DLQ_SUFFIX
        }
)
@Import({PostgresTestDatabase.class, S3TestContainer.class})
class DocumentAnalysisConsumerIntegrationTest {

    @Autowired
    private KafkaTemplate<Object, Object> kafkaTemplate;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private StorageService storageService;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("DOD: Uploading a document results in populated DocumentAnalysis, status transition UPLOADED -> READY, audit event, and outbox event")
    void shouldSuccessfullyAnalyzeUploadedDocument() throws Exception {
        UUID eventId = UUID.randomUUID();
        String filename = "security-policy-update.txt";
        String contentText = """
                DocPilot Security Policy and Compliance Guidelines
                All engineering teams must implement role-based access control and TLS 1.3 encryption.
                Audits will be conducted on a quarterly cadence starting Q4 2026.
                """;

        String storageKey = storageService.upload(filename, contentText.getBytes(StandardCharsets.UTF_8), "text/plain");

        Document doc = Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, filename, storageKey, "text/plain", (long) contentText.length(), null, null);
        doc = documentRepository.save(doc);
        UUID docId = doc.getId();

        DocumentUploadedEvent event = DocumentUploadedEvent.builder()
                .documentId(docId)
                .filename(filename)
                .storageKey(storageKey)
                .contentType("text/plain")
                .fileSize(doc.getFileSize())
                .uploadTimestamp(doc.getCreatedAt())
                .eventId(eventId)
                .build();

        String payload = objectMapper.writeValueAsString(event);
        ProducerRecord<Object, Object> record = new ProducerRecord<>(
                KafkaTopics.DOCUMENT_UPLOADED,
                docId.toString(),
                payload
        );
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        // Send to Kafka
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Await DocumentAnalysis row population and status transition to ANALYZED
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Optional<DocumentAnalysis> analysisOpt = documentAnalysisRepository.findByDocumentId(docId);
            assertThat(analysisOpt).isPresent();

            DocumentAnalysis analysis = analysisOpt.get();
            assertThat(analysis.getSummary()).isNotBlank();
            assertThat(analysis.getExtractedContext()).isNotBlank();
            assertThat(analysis.getCategory()).isNotBlank();
            assertThat(analysis.getRawExtractionJson()).contains("summary");

            Document refreshedDoc = documentRepository.findById(docId).orElseThrow();
            assertThat(refreshedDoc.getStatus()).isEqualTo(DocumentStatus.READY);
        });

        // Verify audit trail
        List<AuditEvent> logs = auditEventRepository.findByDocumentIdOrderByIdAsc(docId);
        assertThat(logs).isNotEmpty();
        assertThat(logs).anyMatch(l -> l.getAction() == AuditAction.DOCUMENT_ANALYZED);

        // Verify OutboxEvent entry
        List<OutboxEvent> outboxEvents = outboxEventRepository.findAll();
        assertThat(outboxEvents).anyMatch(oe ->
                KafkaTopics.DOCUMENT_ANALYZED.equals(oe.getEventType()) &&
                        docId.toString().equals(oe.getAggregateId()) &&
                        !oe.isPublished()
        );

        // Verify Idempotent tracking
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId.toString(), DocumentAnalysisConsumer.CONSUMER_NAME))
                .isTrue();
    }

    @Test
    @DisplayName("DOD: Document status transitions to FAILED with a logged reason on failure path")
    void shouldTransitionToFailedOnFailurePath() throws Exception {
        UUID eventId = UUID.randomUUID();
        String filename = "corrupted-dlq-fail.pdf";

        Document doc = Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, filename, "documents/" + UUID.randomUUID() + "/nonexistent.pdf", "application/pdf", 256L, null, null);
        doc = documentRepository.save(doc);
        UUID docId = doc.getId();

        DocumentUploadedEvent event = DocumentUploadedEvent.builder()
                .documentId(docId)
                .filename(filename)
                .storageKey(doc.getStorageKey())
                .contentType("application/pdf")
                .fileSize(doc.getFileSize())
                .uploadTimestamp(doc.getCreatedAt())
                .eventId(eventId)
                .build();

        // Real failure: the storage key points at an object that was never uploaded,
        // so the download step throws and the consumer must mark the document FAILED.
        String payload = objectMapper.writeValueAsString(event);
        ProducerRecord<Object, Object> record = new ProducerRecord<>(
                KafkaTopics.DOCUMENT_UPLOADED,
                docId.toString(),
                payload
        );
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Await failure transition
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Document refreshedDoc = documentRepository.findById(docId).orElseThrow();
            assertThat(refreshedDoc.getStatus()).isEqualTo(DocumentStatus.FAILED);
        });

        // Verify failure logged in ActivityLog
        List<AuditEvent> logs = auditEventRepository.findByDocumentIdOrderByIdAsc(docId);
        assertThat(logs).isNotEmpty();
        assertThat(logs).anyMatch(l -> l.getAction() == AuditAction.DOCUMENT_ANALYSIS_FAILED && l.getPayload().contains("reason"));
        assertThat(documentRepository.findById(docId).orElseThrow().getFailureReason()).isNotBlank();
    }

    @Test
    @DisplayName("DOD: Duplicate delivery does not re-process already analyzed document")
    void shouldSkipDuplicateMessageIdempotently() throws Exception {
        UUID eventId = UUID.randomUUID();
        String filename = "idempotent-test.txt";
        String contentText = "Annual shareholder report and financial performance overview for fiscal year 2026.";

        String storageKey = storageService.upload(filename, contentText.getBytes(StandardCharsets.UTF_8), "text/plain");

        Document doc = Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, filename, storageKey, "text/plain", (long) contentText.length(), null, null);
        doc = documentRepository.save(doc);
        UUID docId = doc.getId();

        DocumentUploadedEvent event = DocumentUploadedEvent.builder()
                .documentId(docId)
                .filename(filename)
                .storageKey(storageKey)
                .contentType("text/plain")
                .fileSize(doc.getFileSize())
                .uploadTimestamp(doc.getCreatedAt())
                .eventId(eventId)
                .build();

        String payload = objectMapper.writeValueAsString(event);
        ProducerRecord<Object, Object> record = new ProducerRecord<>(
                KafkaTopics.DOCUMENT_UPLOADED,
                docId.toString(),
                payload
        );
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        // Send 1st
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(documentAnalysisRepository.findByDocumentId(docId)).isPresent();
        });

        long initialAnalysisCount = documentAnalysisRepository.count();

        // Send 2nd duplicate
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Allow some time for Kafka consumer to see the duplicate
        Thread.sleep(1500);

        // Ensure analysis count has NOT increased
        assertThat(documentAnalysisRepository.count()).isEqualTo(initialAnalysisCount);
    }

    @Test
    @DisplayName("A late upload event for a READY document (new event id) is skipped: the document is never pulled back")
    void shouldNotReprocessReadyDocument() throws Exception {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("already-analyzed.txt"));
        UUID docId = doc.getId();
        UUID eventId = UUID.randomUUID();
        DocumentUploadedEvent event = DocumentUploadedEvent.builder()
                .documentId(docId)
                .filename(doc.getFilename())
                .storageKey(doc.getStorageKey())
                .contentType(doc.getContentType())
                .fileSize(doc.getFileSize())
                .eventId(eventId)
                .build();
        ProducerRecord<Object, Object> record = new ProducerRecord<>(KafkaTopics.DOCUMENT_UPLOADED, docId.toString(),
                objectMapper.writeValueAsString(event));
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);
        Thread.sleep(1500);

        Document after = documentRepository.findById(docId).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(DocumentStatus.READY);
        assertThat(after.getVersion()).isEqualTo(doc.getVersion());
        assertThat(documentAnalysisRepository.findByDocumentId(docId)).isEmpty();
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(docId)).isEmpty();
    }
}
