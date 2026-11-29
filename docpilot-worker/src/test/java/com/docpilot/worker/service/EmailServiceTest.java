package com.docpilot.worker.service;

import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.worker.delivery.DeliveryOutcome;
import com.docpilot.worker.delivery.DeliveryStateService;
import com.docpilot.worker.delivery.ProtectedCallExecutor;
import com.docpilot.worker.delivery.email.EmailSenderClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EmailServiceTest {

    private static final String RECIPIENT = "notifications@docpilot.internal";

    @Mock
    private DeliveryStateService deliveryState;

    @Mock
    private EmailSenderClient emailSenderClient;

    private ExecutorService executor;
    private EmailService emailService;

    @BeforeEach
    void setUp() {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        emailService = new EmailService(deliveryState, new ProtectedCallExecutor(executor), emailSenderClient,
                CircuitBreaker.ofDefaults("email"), TimeLimiter.of(Duration.ofSeconds(5)), RECIPIENT);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private static Communication approvedEmail(UUID id, String content) {
        Document doc = Document.builder().filename("q3.pdf").build();
        doc.setId(UUID.randomUUID());
        Communication comm = Communication.builder()
                .type(CommunicationType.EMAIL)
                .status(CommunicationStatus.SENDING)
                .generatedContent(content)
                .document(doc)
                .build();
        comm.setId(id);
        return comm;
    }

    @Test
    @DisplayName("Nothing to claim (already sent, in progress, not approved): SKIPPED and no provider call")
    void nothingToClaim_Skipped() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL)).thenReturn(Optional.empty());

        assertThat(emailService.deliver(id, "evt-1", "email-consumer")).isEqualTo(DeliveryOutcome.SKIPPED);
        verify(emailSenderClient, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Concurrent claim by another consumer (optimistic lock): SKIPPED and no provider call")
    void concurrentClaim_Skipped() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenThrow(new OptimisticLockingFailureException("version changed"));

        assertThat(emailService.deliver(id, "evt-1", "email-consumer")).isEqualTo(DeliveryOutcome.SKIPPED);
        verify(emailSenderClient, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("Unknown communication: the error propagates so the record is retried and dead-lettered")
    void unknownCommunication_Propagates() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenThrow(new IllegalArgumentException("Communication not found"));

        assertThatThrownBy(() -> emailService.deliver(id, "evt-1", "email-consumer"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("Successful send: subject parsed from content, SENT recorded with recipient and message id")
    void success_MarksSent() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenReturn(Optional.of(approvedEmail(id, "Subject: Q3 Update\n\nRevenue grew 20%.")));
        when(emailSenderClient.send(RECIPIENT, "Q3 Update", "Revenue grew 20%.")).thenReturn("msg-123");

        assertThat(emailService.deliver(id, "evt-1", "email-consumer")).isEqualTo(DeliveryOutcome.SENT);
        verify(deliveryState).markSent(id, "evt-1", "email-consumer", RECIPIENT, "msg-123");
        verify(deliveryState, never()).markFailed(any(), anyString());
    }

    @Test
    @DisplayName("Provider failure: FAILED recorded with the reason")
    void providerFailure_MarksFailed() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenReturn(Optional.of(approvedEmail(id, "Subject: Hi\n\nBody")));
        when(emailSenderClient.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("SMTP connection refused"));

        assertThat(emailService.deliver(id, "evt-1", "email-consumer")).isEqualTo(DeliveryOutcome.FAILED);
        verify(deliveryState).markFailed(eq(id), contains("SMTP connection refused"));
        verify(deliveryState, never()).markSent(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("Content without a Subject line falls back to a filename-based subject")
    void subjectFallback() {
        assertThat(EmailService.parseSubject("Just a body", "q3.pdf")).isEqualTo("DocPilot Notification: q3.pdf");
        assertThat(EmailService.parseBody("Subject: X\nLine 1\nLine 2")).isEqualTo("Line 1\nLine 2");
    }
}
