package com.docpilot.worker.delivery;

import com.docpilot.common.domain.ActivityLog;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentStatus;
import com.docpilot.common.idempotency.IdempotentConsumerService;
import com.docpilot.common.outbox.OutboxWriter;
import com.docpilot.common.repository.ActivityLogRepository;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.DocumentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveryStateServiceTest {

    @Mock
    private CommunicationRepository communicationRepository;
    @Mock
    private DocumentRepository documentRepository;
    @Mock
    private ActivityLogRepository activityLogRepository;
    @Mock
    private OutboxWriter outboxWriter;
    @Mock
    private IdempotentConsumerService idempotentConsumerService;

    @InjectMocks
    private DeliveryStateService service;

    private static Communication comm(CommunicationType type, CommunicationStatus status) {
        Document doc = Document.builder().filename("f.txt").status(DocumentStatus.APPROVED).build();
        doc.setId(UUID.randomUUID());
        Communication c = Communication.builder().type(type).status(status).document(doc).generatedContent("x").build();
        c.setId(UUID.randomUUID());
        return c;
    }

    @ParameterizedTest
    @EnumSource(value = CommunicationStatus.class, names = {"APPROVED", "FAILED"})
    @DisplayName("APPROVED or FAILED communications are claimed and moved to SENDING")
    void claimsSendableStates(CommunicationStatus status) {
        Communication c = comm(CommunicationType.EMAIL, status);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).contains(c);
        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.SENDING);
        verify(communicationRepository).saveAndFlush(c);
    }

    @ParameterizedTest
    @EnumSource(value = CommunicationStatus.class, names = {"SENT", "SENDING", "DRAFT", "EDITED", "REJECTED"})
    @DisplayName("SENT (duplicate), SENDING (in progress/interrupted) and unapproved states are never claimed")
    void doesNotClaimOtherStates(CommunicationStatus status) {
        Communication c = comm(CommunicationType.EMAIL, status);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).isEmpty();
        assertThat(c.getStatus()).isEqualTo(status);
        verify(communicationRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("A communication of the other channel is ignored")
    void ignoresOtherChannel() {
        Communication c = comm(CommunicationType.SOCIAL, CommunicationStatus.APPROVED);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).isEmpty();
        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.APPROVED);
    }

    @Test
    @DisplayName("markSent: communication and document SENT, event claimed, audit entry, communication.sent via outbox")
    void markSent() {
        Communication c = comm(CommunicationType.EMAIL, CommunicationStatus.SENDING);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));

        service.markSent(c.getId(), "evt-9", "email-consumer", "team@x.com", "msg-1");

        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.SENT);
        assertThat(c.getDocument().getStatus()).isEqualTo(DocumentStatus.SENT);
        verify(idempotentConsumerService).claim("evt-9", "email-consumer");
        verify(activityLogRepository).save(any(ActivityLog.class));
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(c.getId().toString()), eq("communication.sent"),
                any(), any(), any());
    }

    @Test
    @DisplayName("markFailed: communication FAILED (retryable), communication.failed via outbox")
    void markFailed() {
        Communication c = comm(CommunicationType.SOCIAL, CommunicationStatus.SENDING);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));

        service.markFailed(c.getId(), "X API 503");

        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.FAILED);
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(c.getId().toString()), eq("communication.failed"),
                any(), any(), any());
    }
}
