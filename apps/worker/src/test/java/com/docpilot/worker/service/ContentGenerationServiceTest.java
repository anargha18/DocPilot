package com.docpilot.worker.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentAnalysis;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationGeneratedEvent;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.ai.AiUsage;
import com.docpilot.ai.generation.CommunicationWriter;
import com.docpilot.ai.generation.Draft;
import com.docpilot.ai.generation.DraftRequest;
import com.docpilot.ai.generation.GroundingRetriever;
import com.docpilot.ai.generation.GroundingSource;
import com.docpilot.ai.generation.ValidatedCitation;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.persistence.testsupport.NoOpTransactionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ContentGenerationServiceTest {

    private static final String CONSUMER = "communication-generation-consumer";

    @Mock
    private CommunicationRepository communicationRepository;

    @Mock
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Mock
    private AuditTrail auditTrail;

    @Mock
    private OutboxWriter outboxWriter;

    @Mock
    private IdempotentConsumerService idempotentConsumerService;

    @Mock
    private GroundingRetriever groundingRetriever;

    @Mock
    private CommunicationWriter communicationWriter;

    private static final AiUsage USAGE = new AiUsage("model-x", "email.v1@0123456789ab", 900, 150, 1200,
            new BigDecimal("0.000600"));
    private static final List<GroundingSource> SOURCES = List.of(GroundingSource.of(2, "Target is 20% growth."));

    private ContentGenerationService service;
    private Document document;

    @BeforeEach
    void setUp() {
        service = new ContentGenerationService(communicationRepository, documentAnalysisRepository, auditTrail,
                outboxWriter, idempotentConsumerService, groundingRetriever, communicationWriter,
                JsonMapper.builder().build(), new NoOpTransactionManager());
        document = DomainFixtures.withId(DomainFixtures.readyDocument("memo.pdf"));
        DocumentAnalysis analysis = DocumentAnalysis.of(document);
        analysis.update("Strategic targets for FY27", "Annual strategic plan", "REPORT", "[\"20% growth\"]", null);
        lenient().when(documentAnalysisRepository.findByDocumentId(document.getId())).thenReturn(Optional.of(analysis));
        lenient().when(communicationRepository.save(any(Communication.class))).thenAnswer(i -> i.getArgument(0));
    }

    private Communication stored(Communication communication) {
        DomainFixtures.withId(communication);
        when(communicationRepository.findByIdWithDocument(communication.getId())).thenReturn(Optional.of(communication));
        return communication;
    }

    private Communication requested(CommunicationType type) {
        return stored(Communication.request(document, type, "formal", null, "corr-1"));
    }

    private void stubSources() {
        when(groundingRetriever.sources(document.getId(), "Strategic targets for FY27", List.of("20% growth")))
                .thenReturn(SOURCES);
    }

    @Test
    @DisplayName("Email: structured draft stored as DRAFT revision 1 with model, prompt version and citations; audited; communication.generated queued")
    @SuppressWarnings("unchecked")
    void generatesEmailDraft() {
        Communication comm = requested(CommunicationType.EMAIL);
        stubSources();
        ArgumentCaptor<DraftRequest> request = ArgumentCaptor.forClass(DraftRequest.class);
        when(communicationWriter.writeEmail(request.capture())).thenReturn(new Draft("FY27 Targets",
                "Dear Team, our goal is 20% growth.", List.of(new ValidatedCitation("S3", 2, "Target is 20% growth", true)),
                false, 1, USAGE));

        Communication result = service.generate(comm.getId(), "evt-1", CONSUMER);

        assertThat(request.getValue().sources()).isEqualTo(SOURCES);
        assertThat(request.getValue().tone()).isEqualTo("formal");
        assertThat(request.getValue().communicationId()).isEqualTo(comm.getId());
        assertThat(result.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(result.getSubject()).isEqualTo("FY27 Targets");
        assertThat(result.getBody()).isEqualTo("Dear Team, our goal is 20% growth.");
        assertThat(result.getModel()).isEqualTo("model-x");
        assertThat(result.getPromptVersion()).isEqualTo("email.v1@0123456789ab");
        assertThat(result.getCitationsJson()).contains("\"sourceId\":\"S3\"", "\"chunkIndex\":2", "\"verified\":true");
        assertThat(result.getGenerationAttempts()).isEqualTo(1);
        assertThat(result.getRevisions()).hasSize(1);
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
        verify(idempotentConsumerService).claim("evt-1", CONSUMER);
        verify(auditTrail).communication(eq(result), eq(AuditAction.COMMUNICATION_GENERATED), anyString(), anyMap());

        ArgumentCaptor<Function<UUID, Object>> payload = ArgumentCaptor.forClass(Function.class);
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(comm.getId().toString()), eq("communication.generated"),
                payload.capture(), eq("corr-1"));
        CommunicationGeneratedEvent event = (CommunicationGeneratedEvent) payload.getValue().apply(UUID.randomUUID());
        assertThat(event.getSubject()).isEqualTo("FY27 Targets");
        assertThat(event.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
    }

    @Test
    @DisplayName("Social: written with the platform limit; no subject")
    void writesSocialPost() {
        Communication comm = requested(CommunicationType.SOCIAL);
        stubSources();
        when(communicationWriter.writeSocial(any(DraftRequest.class), eq(Communication.SOCIAL_MAX_CHARS)))
                .thenReturn(new Draft(null, "FY27: 20% growth #DocPilot", List.of(), false, 0, USAGE));

        Communication result = service.generate(comm.getId(), "evt-2", CONSUMER);

        assertThat(result.getBody()).isEqualTo("FY27: 20% growth #DocPilot");
        assertThat(result.getSubject()).isNull();
        assertThat(result.getCitationsJson()).isEqualTo("[]");
    }

    @Test
    @DisplayName("An already generated communication is skipped without calling the LLM")
    void skipsGeneratedCommunication() {
        Communication draft = stored(DomainFixtures.emailDraft(document));

        assertThat(service.generate(draft.getId(), "evt-3", CONSUMER)).isNull();
        verifyNoInteractions(communicationWriter, groundingRetriever, outboxWriter, idempotentConsumerService);
    }

    @Test
    @DisplayName("An AI failure records GENERATION_FAILED (audit + communication.generation-failed) and is rethrown for Kafka")
    void recordsFailureAndRethrows() {
        Communication comm = requested(CommunicationType.EMAIL);
        stubSources();
        when(communicationWriter.writeEmail(any())).thenThrow(new IllegalStateException("provider down"));

        assertThatThrownBy(() -> service.generate(comm.getId(), "evt-4", CONSUMER))
                .isInstanceOf(IllegalStateException.class).hasMessage("provider down");

        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.GENERATION_FAILED);
        assertThat(comm.getFailureReason()).contains("provider down");
        verify(auditTrail).communication(eq(comm), eq(AuditAction.COMMUNICATION_GENERATION_FAILED), anyString(), anyMap());
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(comm.getId().toString()),
                eq("communication.generation-failed"), any(), any());
        verify(idempotentConsumerService, never()).claim(anyString(), anyString());
    }

    @Test
    @DisplayName("A Kafka retry after a failure generates normally")
    void retryAfterFailureSucceeds() {
        Communication comm = requested(CommunicationType.SOCIAL);
        comm.startGeneration();
        comm.markGenerationFailed("timeout");
        stubSources();
        when(communicationWriter.writeSocial(any(), anyInt()))
                .thenReturn(new Draft(null, "Second time lucky #DocPilot", List.of(), false, 0, USAGE));

        Communication result = service.generate(comm.getId(), "evt-5", CONSUMER);

        assertThat(result.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(result.getGenerationAttempts()).isEqualTo(2);
        assertThat(result.getFailureReason()).isNull();
    }

    @Test
    @DisplayName("An unknown communication raises NotFoundException")
    void unknownCommunication() {
        UUID id = UUID.randomUUID();
        when(communicationRepository.findByIdWithDocument(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.generate(id, "evt-6", CONSUMER)).isInstanceOf(NotFoundException.class);
    }
}
