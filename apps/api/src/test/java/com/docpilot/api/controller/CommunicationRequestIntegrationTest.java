package com.docpilot.api.controller;

import com.docpilot.api.events.DocumentEventStream;
import com.docpilot.api.events.PipelineEventListener;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.AuditEvent;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.messaging.outbox.OutboxEvent;
import com.docpilot.messaging.event.KafkaTopics;
import com.docpilot.persistence.AuditEventRepository;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentRepository;
import com.docpilot.messaging.outbox.OutboxEventRepository;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import com.docpilot.api.testsupport.WithDocPilotUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static com.docpilot.api.testsupport.TestUsers.me;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F-05: requesting a communication is asynchronous; progress is streamed with Server-Sent Events. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@WithDocPilotUser
@Import(PostgresTestDatabase.class)
class CommunicationRequestIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private PipelineEventListener pipelineEventListener;

    @Autowired
    private DocumentEventStream eventStream;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("POST returns 202 with a REQUESTED communication, audits it and queues communication.requested; no AI call")
    void requestIsAcceptedAndQueued() throws Exception {
        Document doc = documentRepository.save(DomainFixtures.readyDocument(me(), "launch.txt"));

        String body = mockMvc.perform(post("/api/v1/documents/" + doc.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\": \"EMAIL\", \"tone\": \"formal\"}"))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", containsString("/api/v1/communications/")))
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.type").value("EMAIL"))
                .andExpect(jsonPath("$.body").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        Communication comm = communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId()).get(0);
        assertThat(body).contains(comm.getId().toString());
        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.REQUESTED);
        assertThat(comm.getTone()).isEqualTo("formal");

        List<OutboxEvent> events = outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", comm.getId().toString());
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.getEventType()).isEqualTo(KafkaTopics.COMMUNICATION_REQUESTED);
            assertThat(e.getPayload()).contains(doc.getId().toString()).contains("formal");
        });
        assertThat(auditEventRepository.findByDocumentIdOrderByIdAsc(doc.getId()))
                .extracting(AuditEvent::getAction).containsExactly(AuditAction.COMMUNICATION_REQUESTED);
    }

    @Test
    @DisplayName("Requests for an unfinished document are rejected with 409, unknown documents with 404, no type with 400")
    void invalidRequests() throws Exception {
        Document processing = documentRepository.save(DomainFixtures.processingDocument(me()));
        mockMvc.perform(post("/api/v1/documents/" + processing.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\": \"EMAIL\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/documents/" + UUID.randomUUID() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"type\": \"EMAIL\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/documents/" + processing.getId() + "/communications")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        assertThat(communicationRepository.findByDocument_IdOrderByCreatedAtAsc(processing.getId())).isEmpty();
    }

    @Test
    @DisplayName("POST /retry requests generation again only after it failed for good")
    void retryAfterGenerationFailure() throws Exception {
        Document doc = documentRepository.save(DomainFixtures.readyDocument(me()));
        Communication failed = new TransactionTemplate(transactionManager).execute(status -> {
            Communication c = Communication.request(doc, CommunicationType.SOCIAL, null, null, null);
            c.startGeneration();
            c.markGenerationFailed("LLM unavailable");
            return communicationRepository.save(c);
        });

        mockMvc.perform(post("/api/v1/communications/" + failed.getId() + "/retry"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("REQUESTED"));
        mockMvc.perform(post("/api/v1/communications/" + failed.getId() + "/retry"))
                .andExpect(status().isConflict());
        assertThat(outboxEventRepository.findByAggregateTypeAndAggregateId("COMMUNICATION", failed.getId().toString()))
                .extracting(OutboxEvent::getEventType).containsExactly(KafkaTopics.COMMUNICATION_REQUESTED);
    }

    @Test
    @DisplayName("SSE: the stream starts with a snapshot and forwards status events of that document only")
    void eventStreamForwardsStatusChanges() throws Exception {
        Document doc = documentRepository.save(DomainFixtures.readyDocument(me(), "stream.txt"));
        Document other = documentRepository.save(DomainFixtures.readyDocument(me(), "other.txt"));

        MvcResult stream = mockMvc.perform(get("/api/v1/documents/" + doc.getId() + "/events")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(request().asyncStarted())
                .andReturn();
        await().until(() -> eventStream.subscriberCount(doc.getId()) == 1);

        UUID communicationId = UUID.randomUUID();
        pipelineEventListener.onEvent(new ConsumerRecord<>(KafkaTopics.COMMUNICATION_GENERATED, 0, 0L,
                communicationId.toString(), """
                {"eventId":"%s","documentId":"%s","communicationId":"%s","type":"EMAIL","status":"DRAFT",
                 "generatedContent":"secret draft text"}""".formatted(UUID.randomUUID(), doc.getId(), communicationId)));
        pipelineEventListener.onEvent(new ConsumerRecord<>(KafkaTopics.DOCUMENT_ANALYZED, 0, 1L,
                other.getId().toString(), "{\"documentId\":\"%s\"}".formatted(other.getId())));

        String content = stream.getResponse().getContentAsString();
        assertThat(content).contains("event:snapshot").contains("\"filename\":\"stream.txt\"");
        assertThat(content).contains("event:communication.generated").contains(communicationId.toString())
                .contains("\"status\":\"DRAFT\"");
        assertThat(content).as("generated text is not streamed").doesNotContain("secret draft text");
        assertThat(content).as("other documents' events are not streamed").doesNotContain(other.getId().toString());
    }

    @Test
    @DisplayName("SSE for an unknown document returns 404")
    void eventStreamUnknownDocument() throws Exception {
        mockMvc.perform(get("/api/v1/documents/" + UUID.randomUUID() + "/events").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound());
    }
}
