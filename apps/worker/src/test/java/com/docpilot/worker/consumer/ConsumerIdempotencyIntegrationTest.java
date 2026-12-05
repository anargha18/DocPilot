package com.docpilot.worker.consumer;

import com.docpilot.worker.support.KafkaTestRecords;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.messaging.event.CommunicationApprovedEvent;
import com.docpilot.messaging.event.DocumentUploadedEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.messaging.idempotency.ProcessedEventRepository;
import com.docpilot.storage.StorageService;
import com.docpilot.worker.delivery.social.XApiClient;
import tools.jackson.databind.ObjectMapper;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.internet.MimeMessage;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import com.docpilot.storage.testsupport.S3TestContainer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "docpilot.outbox.relay.enabled=false",
        "docpilot.dummy-consumer.enabled=false",
        "docpilot.analysis-consumer.enabled=true",
        "docpilot.email-consumer.enabled=true",
        "docpilot.social-consumer.enabled=true",
        "docpilot.ai.mock=true",
        "spring.ai.vectorstore.type=simple",
        "docpilot.delivery.email.default-recipient=recipient@example.com",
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
                KafkaTopics.COMMUNICATION_APPROVED,
                KafkaTopics.COMMUNICATION_DELIVERED,
                KafkaTopics.COMMUNICATION_FAILED
        }
)
@Import({PostgresTestDatabase.class, S3TestContainer.class})
class ConsumerIdempotencyIntegrationTest {

    private static GreenMail greenMail;
    private static final int SMTP_PORT = 3026;

    @BeforeAll
    static void startGreenMail() {
        ServerSetup setup = new ServerSetup(SMTP_PORT, "127.0.0.1", ServerSetup.PROTOCOL_SMTP);
        greenMail = new GreenMail(setup);
        greenMail.start();
    }

    @AfterAll
    static void stopGreenMail() {
        if (greenMail != null) {
            greenMail.stop();
        }
    }

    @DynamicPropertySource
    static void overrideMailProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> SMTP_PORT);
    }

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
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private StorageService storageService;

    @MockitoSpyBean
    private XApiClient xApiClient;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        if (!greenMail.isRunning()) {
            greenMail.start();
        }
        greenMail.reset();
    }

    @Test
    @DisplayName("DOD Idempotency 1: Replaying document.uploaded twice to DocumentAnalysisConsumer executes analysis once with no duplicate DB writes")
    void shouldEnforceIdempotencyForDocumentAnalysisConsumer() throws Exception {
        UUID eventId = UUID.randomUUID();
        String filename = "idempotency-doc-" + UUID.randomUUID() + ".txt";
        String content = "DocPilot Q4 Strategy: Scaling distributed processing and AI content automation.";
        String storageKey = storageService.upload(filename, content.getBytes(StandardCharsets.UTF_8), "text/plain");

        Document doc = Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, filename, storageKey, "text/plain", (long) content.length(), null, null);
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

        // Send 1st Kafka message
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Await 1st processing
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Document refreshed = documentRepository.findById(docId).orElseThrow();
            assertThat(refreshed.getStatus()).isEqualTo(DocumentStatus.READY);
            assertThat(documentAnalysisRepository.findByDocumentId(docId)).isPresent();
        });

        long initialAnalysisCount = documentAnalysisRepository.count();
        long initialActivityLogCount = auditEventRepository.findByDocumentIdOrderByIdAsc(docId).size();
        long initialOutboxCount = outboxEventRepository.count();

        // Send 2nd duplicate Kafka message
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Wait to allow consumer to receive and process
        Thread.sleep(1500);

        // Verify NO duplicate DB writes
        assertThat(documentAnalysisRepository.count()).isEqualTo(initialAnalysisCount);
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(docId).size()).isEqualTo(initialActivityLogCount);
        assertThat(outboxEventRepository.count()).isEqualTo(initialOutboxCount);
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId.toString(), DocumentAnalysisConsumer.CONSUMER_NAME))
                .isTrue();
    }

    @Test
    @DisplayName("DOD Idempotency 2: Replaying content.approved twice for EMAIL to EmailDeliveryConsumer results in NO duplicate email and NO duplicate DB write")
    void shouldEnforceIdempotencyForEmailDeliveryConsumer() throws Exception {
        UUID eventId = UUID.randomUUID();
        Document doc = DomainFixtures.ready(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "q4-email-announcement.pdf", "documents/" + UUID.randomUUID() + "/email.pdf", "application/pdf", 1024L, null, null));
        doc = documentRepository.save(doc);

        String emailContent = "Subject: Q4 Milestone Reached\n\nDear Team, we exceeded our Q4 milestones!";
        Communication comm = DomainFixtures.approved(DomainFixtures.draftFromText(doc, CommunicationType.EMAIL, emailContent));
        comm = communicationRepository.save(comm);
        UUID commId = comm.getId();

        CommunicationApprovedEvent event = CommunicationApprovedEvent.builder()
                .eventId(eventId)
                .documentId(doc.getId())
                .communicationId(commId)
                .type(CommunicationType.EMAIL)
                .approvedContent(emailContent)
                .status(CommunicationStatus.APPROVED)
                .approvedAt(Instant.now())
                .build();

        String payload = objectMapper.writeValueAsString(event);
        ProducerRecord<Object, Object> record = new ProducerRecord<>(
                KafkaTopics.COMMUNICATION_APPROVED,
                commId.toString(),
                payload
        );
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        // Send 1st Kafka message
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Await delivery
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Communication updated = communicationRepository.findById(commId).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(CommunicationStatus.SENT);
        });

        // Exactly 1 email received by GreenMail
        MimeMessage[] messages = greenMail.getReceivedMessages();
        assertThat(messages).hasSize(1);

        long initialActivityLogs = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()).stream()
                .filter(l -> l.getAction() == AuditAction.COMMUNICATION_SENT)
                .count();
        long initialSentOutbox = outboxEventRepository.findAll().stream()
                .filter(oe -> KafkaTopics.COMMUNICATION_DELIVERED.equals(oe.getEventType()) && commId.toString().equals(oe.getAggregateId()))
                .count();

        assertThat(initialActivityLogs).isEqualTo(1);
        assertThat(initialSentOutbox).isEqualTo(1);

        // Send 2nd duplicate Kafka message with same eventId
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Allow consumer time to process
        Thread.sleep(1500);

        // Crucial assertions: NO duplicate email sent, NO duplicate DB writes
        assertThat(greenMail.getReceivedMessages()).hasSize(1);

        long subsequentActivityLogs = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()).stream()
                .filter(l -> l.getAction() == AuditAction.COMMUNICATION_SENT)
                .count();
        long subsequentSentOutbox = outboxEventRepository.findAll().stream()
                .filter(oe -> KafkaTopics.COMMUNICATION_DELIVERED.equals(oe.getEventType()) && commId.toString().equals(oe.getAggregateId()))
                .count();

        assertThat(subsequentActivityLogs).isEqualTo(1);
        assertThat(subsequentSentOutbox).isEqualTo(1);
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId.toString(), EmailDeliveryConsumer.CONSUMER_NAME))
                .isTrue();
    }

    @Test
    @DisplayName("DOD Idempotency 3: Replaying content.approved twice for SOCIAL to SocialMediaDeliveryConsumer results in NO duplicate tweet and NO duplicate DB write")
    void shouldEnforceIdempotencyForSocialMediaDeliveryConsumer() throws Exception {
        UUID eventId = UUID.randomUUID();
        Document doc = DomainFixtures.ready(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "social-launch.pdf", "documents/" + UUID.randomUUID() + "/social.pdf", "application/pdf", 512L, null, null));
        doc = documentRepository.save(doc);

        String tweetContent = "Announcing DocPilot 2.0 with hardened distributed reliability! #DocPilot #AI";
        Communication comm = DomainFixtures.approved(DomainFixtures.draftFromText(doc, CommunicationType.SOCIAL, tweetContent));
        comm = communicationRepository.save(comm);
        UUID commId = comm.getId();

        CommunicationApprovedEvent event = CommunicationApprovedEvent.builder()
                .eventId(eventId)
                .documentId(doc.getId())
                .communicationId(commId)
                .type(CommunicationType.SOCIAL)
                .approvedContent(tweetContent)
                .status(CommunicationStatus.APPROVED)
                .approvedAt(Instant.now())
                .build();

        String payload = objectMapper.writeValueAsString(event);
        ProducerRecord<Object, Object> record = new ProducerRecord<>(
                KafkaTopics.COMMUNICATION_APPROVED,
                commId.toString(),
                payload
        );
        record.headers().add(new RecordHeader("X-Event-Id", eventId.toString().getBytes(StandardCharsets.UTF_8)));

        // Send 1st Kafka message
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Await delivery
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            Communication updated = communicationRepository.findById(commId).orElseThrow();
            assertThat(updated.getStatus()).isEqualTo(CommunicationStatus.SENT);
        });

        verify(xApiClient, times(1)).postTweet(anyString());

        long initialActivityLogs = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()).stream()
                .filter(l -> l.getAction() == AuditAction.COMMUNICATION_SENT)
                .count();
        long initialSentOutbox = outboxEventRepository.findAll().stream()
                .filter(oe -> KafkaTopics.COMMUNICATION_DELIVERED.equals(oe.getEventType()) && commId.toString().equals(oe.getAggregateId()))
                .count();

        assertThat(initialActivityLogs).isEqualTo(1);
        assertThat(initialSentOutbox).isEqualTo(1);

        // Send 2nd duplicate Kafka message with same eventId
        kafkaTemplate.send(KafkaTestRecords.copyOf(record)).get(5, TimeUnit.SECONDS);

        // Allow consumer time to process
        Thread.sleep(1500);

        // Crucial assertions: NO duplicate tweet call, NO duplicate DB writes
        verify(xApiClient, times(1)).postTweet(anyString());

        long subsequentActivityLogs = auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()).stream()
                .filter(l -> l.getAction() == AuditAction.COMMUNICATION_SENT)
                .count();
        long subsequentSentOutbox = outboxEventRepository.findAll().stream()
                .filter(oe -> KafkaTopics.COMMUNICATION_DELIVERED.equals(oe.getEventType()) && commId.toString().equals(oe.getAggregateId()))
                .count();

        assertThat(subsequentActivityLogs).isEqualTo(1);
        assertThat(subsequentSentOutbox).isEqualTo(1);
        assertThat(processedEventRepository.existsByEventIdAndConsumerName(eventId.toString(), SocialMediaDeliveryConsumer.CONSUMER_NAME))
                .isTrue();
    }
}
