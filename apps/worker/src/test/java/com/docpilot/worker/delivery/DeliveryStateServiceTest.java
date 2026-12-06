package com.docpilot.worker.delivery;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.idempotency.IdempotentConsumerService;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DeliveryStateServiceTest {

    @Mock
    private CommunicationRepository communicationRepository;
    @Mock
    private AuditTrail auditTrail;
    @Mock
    private OutboxWriter outboxWriter;
    @Mock
    private IdempotentConsumerService idempotentConsumerService;

    @InjectMocks
    private DeliveryStateService service;

    /** A communication of the given type driven into {@code status} through the real transitions. */
    private Communication stored(CommunicationType type, CommunicationStatus status) {
        Document doc = DomainFixtures.withId(DomainFixtures.readyDocument("f.txt"));
        Communication c = DomainFixtures.draft(doc, type);
        switch (status) {
            case DRAFT -> { }
            case APPROVED -> DomainFixtures.approved(c);
            case REJECTED -> c.reject();
            case SENDING -> DomainFixtures.sending(c);
            case SENT -> DomainFixtures.sent(c);
            case FAILED -> DomainFixtures.failed(c, "earlier failure");
        }
        DomainFixtures.withId(c);
        when(communicationRepository.findByIdWithDocument(c.getId())).thenReturn(Optional.of(c));
        return c;
    }

    @ParameterizedTest
    @EnumSource(value = CommunicationStatus.class, names = {"APPROVED", "FAILED"})
    @DisplayName("APPROVED or FAILED communications are claimed and moved to SENDING")
    void claimsSendableStates(CommunicationStatus status) {
        Communication c = stored(CommunicationType.EMAIL, status);
        int attemptsBefore = c.getDeliveryAttempts();

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).contains(c);
        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.SENDING);
        assertThat(c.getDeliveryAttempts()).isEqualTo(attemptsBefore + 1);
        verify(communicationRepository).saveAndFlush(c);
    }

    @ParameterizedTest
    @EnumSource(value = CommunicationStatus.class, names = {"SENT", "SENDING", "DRAFT", "REJECTED"})
    @DisplayName("SENT (duplicate), SENDING (in progress/interrupted) and unapproved states are never claimed")
    void doesNotClaimOtherStates(CommunicationStatus status) {
        Communication c = stored(CommunicationType.EMAIL, status);

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).isEmpty();
        assertThat(c.getStatus()).isEqualTo(status);
        verify(communicationRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("A communication of the other channel is ignored")
    void ignoresOtherChannel() {
        Communication c = stored(CommunicationType.SOCIAL, CommunicationStatus.APPROVED);

        assertThat(service.claimForSending(c.getId(), CommunicationType.EMAIL)).isEmpty();
        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.APPROVED);
    }

    @Test
    @DisplayName("An unknown communication raises NotFoundException (the Kafka record is retried, then dead-lettered)")
    void unknownCommunication() {
        UUID id = UUID.randomUUID();
        when(communicationRepository.findByIdWithDocument(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.claimForSending(id, CommunicationType.EMAIL)).isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("markSent: communication SENT with delivery facts, event claimed, audited, communication.sent via outbox; document untouched")
    void markSent() {
        Communication c = stored(CommunicationType.EMAIL, CommunicationStatus.SENDING);
        Instant before = Instant.now();

        service.markSent(c.getId(), "evt-9", "email-consumer", "team@x.com", DeliveryReceipt.real("msg-1"));

        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.SENT);
        assertThat(c.getDestination()).isEqualTo("team@x.com");
        assertThat(c.getExternalId()).isEqualTo("msg-1");
        assertThat(c.isDeliverySimulated()).isFalse();
        assertThat(c.getSentAt()).isAfterOrEqualTo(before);
        assertThat(c.getDocument().getStatus()).isEqualTo(DocumentStatus.READY);
        verify(idempotentConsumerService).tryClaim("evt-9", "email-consumer");
        verify(auditTrail).communication(eq(c), eq(AuditAction.COMMUNICATION_SENT), anyString(), anyMap());
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(c.getId().toString()), eq("communication.delivered"),
                any(), any());
    }

    @Test
    @DisplayName("markFailed: communication FAILED (retryable) with the reason, audited, communication.failed via outbox")
    void markFailed() {
        Communication c = stored(CommunicationType.SOCIAL, CommunicationStatus.SENDING);

        service.markFailed(c.getId(), "X API 503");

        assertThat(c.getStatus()).isEqualTo(CommunicationStatus.FAILED);
        assertThat(c.getFailureReason()).isEqualTo("X API 503");
        verify(auditTrail).communication(eq(c), eq(AuditAction.COMMUNICATION_DELIVERY_FAILED), anyString(), anyMap());
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(c.getId().toString()), eq("communication.failed"),
                any(), any());
    }
}
