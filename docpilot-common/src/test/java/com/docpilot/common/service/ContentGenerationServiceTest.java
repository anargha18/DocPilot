package com.docpilot.common.service;

import com.docpilot.common.ai.AiGenerationException;
import com.docpilot.common.audit.AuditTrail;
import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEntityType;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentAnalysis;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.domain.NotFoundException;
import com.docpilot.common.observability.DocPilotTracer;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.DocumentAnalysisRepository;
import com.docpilot.common.repository.DocumentRepository;
import com.docpilot.common.retry.RetryHelper;
import com.docpilot.common.testsupport.DomainFixtures;
import com.docpilot.common.testsupport.NoOpTransactionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ContentGenerationServiceTest {

    @Mock
    private DocumentRepository documentRepository;

    @Mock
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Mock
    private CommunicationRepository communicationRepository;

    @Mock
    private AuditTrail auditTrail;

    @Mock
    private OutboxWriter outboxWriter;

    @Mock
    private DocumentEmbeddingService documentEmbeddingService;

    @Mock
    private ChatClient chatClient;

    @Mock
    private ChatClient.ChatClientRequestSpec requestSpec;

    @Mock
    private ChatClient.CallResponseSpec callResponseSpec;

    @Mock
    private ObjectProvider<DocPilotTracer> tracerProvider;

    private ContentGenerationService contentGenerationService;

    @BeforeEach
    void setUp() {
        lenient().when(tracerProvider.getIfAvailable()).thenReturn(null);
        lenient().when(communicationRepository.save(any(Communication.class)))
                .thenAnswer(i -> DomainFixtures.withId(i.getArgument(0)));

        RetryHelper retryHelper = new RetryHelper(1, 1, 1.0, 10, new ObjectProvider<>() {
            @Override
            public com.docpilot.common.observability.DocPilotMetrics getObject(Object... args) { return null; }
            @Override
            public com.docpilot.common.observability.DocPilotMetrics getIfAvailable() { return null; }
            @Override
            public com.docpilot.common.observability.DocPilotMetrics getIfUnique() { return null; }
            @Override
            public com.docpilot.common.observability.DocPilotMetrics getObject() { return null; }
        });

        contentGenerationService = new ContentGenerationService(documentRepository, documentAnalysisRepository,
                communicationRepository, auditTrail, outboxWriter, documentEmbeddingService, chatClient, retryHelper,
                tracerProvider, new NoOpTransactionManager());
    }

    private Document storedReadyDocument(String category, String summary) {
        Document document = DomainFixtures.withId(DomainFixtures.readyDocument("memo.pdf"));
        DocumentAnalysis analysis = DocumentAnalysis.of(document);
        analysis.update(summary, "Annual strategic plan", category, "[]", null);
        when(documentRepository.findById(document.getId())).thenReturn(Optional.of(document));
        when(documentAnalysisRepository.findByDocumentId(document.getId())).thenReturn(Optional.of(analysis));
        return document;
    }

    private void stubChat(String content) {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(anyString())).thenReturn(requestSpec);
        when(requestSpec.user(anyString())).thenReturn(requestSpec);
        when(requestSpec.call()).thenReturn(callResponseSpec);
        when(callResponseSpec.content()).thenReturn(content);
    }

    @Test
    @DisplayName("generateContent: unknown document -> NotFoundException; unfinished document -> 409, nothing written")
    void generateContent_InvalidState_Throws() {
        UUID docId = UUID.randomUUID();
        when(documentRepository.findById(docId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> contentGenerationService.generateContent(docId, CommunicationType.EMAIL, "Professional", null))
                .isInstanceOf(NotFoundException.class);

        Document processing = DomainFixtures.withId(DomainFixtures.processingDocument(), docId);
        when(documentRepository.findById(docId)).thenReturn(Optional.of(processing));
        assertThatThrownBy(() -> contentGenerationService.generateContent(docId, CommunicationType.EMAIL, "Professional", null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("analysis has finished");

        verifyNoInteractions(chatClient, communicationRepository, auditTrail, outboxWriter);
    }

    @Test
    @DisplayName("generateContent: email subject is split from the body; draft, audit and outbox event are written")
    void generateContent_Email_Success() {
        Document document = storedReadyDocument("EXECUTIVE", "Strategic targets for FY27");
        when(documentEmbeddingService.similaritySearchByDocument(any(UUID.class), anyString(), anyInt()))
                .thenReturn(List.of(new org.springframework.ai.document.Document("Target is 20% growth")));
        stubChat("Subject: FY27 Targets\n\nDear Team, our goal is 20% growth.");

        Communication result = contentGenerationService.generateContent(document.getId(), CommunicationType.EMAIL, "formal", null);

        assertThat(result.getType()).isEqualTo(CommunicationType.EMAIL);
        assertThat(result.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(result.getSubject()).isEqualTo("FY27 Targets");
        assertThat(result.getBody()).isEqualTo("Dear Team, our goal is 20% growth.");
        assertThat(result.getRevisions()).hasSize(1);
        assertThat(document.getStatus()).as("generation never changes the document").isEqualTo(DocumentStatus.READY);

        verify(auditTrail).communication(eq(result), eq(AuditAction.COMMUNICATION_GENERATED), anyString(), anyMap());
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(result.getId().toString()), eq("content.generated"),
                any(), eq(document.getCorrelationId()), any());
        verify(documentRepository, never()).save(any(Document.class));
    }

    @Test
    @DisplayName("generateContent truncates a social post exceeding 280 characters")
    void generateContent_SocialTruncatesTo280() {
        Document document = storedReadyDocument("NEWS", "Major product launch");
        stubChat("X".repeat(300));

        Communication result = contentGenerationService.generateContent(document.getId(), CommunicationType.SOCIAL, null, "X/Twitter");

        assertThat(result.getBody()).hasSizeLessThanOrEqualTo(280).endsWith("...");
        assertThat(result.getSubject()).isNull();
    }

    @Test
    @DisplayName("An AI failure raises AiGenerationException, audits the failure, and writes no draft")
    void generateContent_AiFailure_DocumentStaysUsable() {
        Document document = storedReadyDocument("NEWS", "Launch");
        when(chatClient.prompt()).thenThrow(new RuntimeException("provider down"));

        assertThatThrownBy(() -> contentGenerationService.generateContent(document.getId(), CommunicationType.EMAIL, null, null))
                .isInstanceOf(AiGenerationException.class);

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
        verify(communicationRepository, never()).save(any(Communication.class));
        verify(auditTrail).record(eq(document.getId()), eq(AuditEntityType.DOCUMENT), eq(document.getId()),
                eq(AuditAction.COMMUNICATION_GENERATION_FAILED), anyString(), anyMap(), isNull());
        verifyNoInteractions(outboxWriter);
    }

    @Test
    @DisplayName("Several drafts per document and channel are allowed; each is independent")
    void generateContent_SecondChannel() {
        Document document = storedReadyDocument("NEWS", "Launch");
        stubChat("Short social post #DocPilot");

        Communication first = contentGenerationService.generateContent(document.getId(), CommunicationType.SOCIAL, null, null);
        Communication second = contentGenerationService.generateContent(document.getId(), CommunicationType.SOCIAL, null, null);

        assertThat(first.getId()).isNotEqualTo(second.getId());
        assertThat(second.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
    }
}
