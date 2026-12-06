package com.docpilot.worker.delivery;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.NotFoundException;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.worker.delivery.email.EmailSenderClient;
import com.docpilot.worker.delivery.social.XApiClient;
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
import java.util.List;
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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The shared delivery flow (F-16) with both real channels and mocked providers. */
@ExtendWith(MockitoExtension.class)
class DeliveryServiceTest {

    private static final String RECIPIENT = "notifications@docpilot.internal";

    @Mock
    private DeliveryStateService deliveryState;

    @Mock
    private EmailSenderClient emailSenderClient;

    @Mock
    private XApiClient xApiClient;

    private ExecutorService executor;
    private DeliveryService deliveryService;

    @BeforeEach
    void setUp() {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        TimeLimiter timeLimiter = TimeLimiter.of(Duration.ofSeconds(5));
        deliveryService = new DeliveryService(deliveryState, new ProtectedCallExecutor(executor), List.of(
                new EmailDeliveryChannel(emailSenderClient, CircuitBreaker.ofDefaults("email"), timeLimiter, RECIPIENT),
                new SocialDeliveryChannel(xApiClient, CircuitBreaker.ofDefaults("social"), timeLimiter)));
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    /** A communication claimed for sending (SENDING), as DeliveryStateService.claimForSending returns it. */
    private static Communication claimed(UUID id, CommunicationType type, String subject, String body) {
        Document doc = DomainFixtures.withId(DomainFixtures.readyDocument("q3.pdf"));
        Communication comm = Communication.draft(doc, type, subject, body, null);
        DomainFixtures.sending(comm);
        return DomainFixtures.withId(comm, id);
    }

    @Test
    @DisplayName("Nothing to claim (already sent, in progress, not approved): SKIPPED and no provider call")
    void nothingToClaim_Skipped() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL)).thenReturn(Optional.empty());

        assertThat(deliveryService.deliver(CommunicationType.EMAIL, id, "evt-1", "email-consumer"))
                .isEqualTo(DeliveryOutcome.SKIPPED);
        verifyNoInteractions(emailSenderClient);
    }

    @Test
    @DisplayName("Concurrent claim by another consumer (optimistic lock): SKIPPED and no provider call")
    void concurrentClaim_Skipped() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.SOCIAL))
                .thenThrow(new OptimisticLockingFailureException("version changed"));

        assertThat(deliveryService.deliver(CommunicationType.SOCIAL, id, "evt-1", "social-consumer"))
                .isEqualTo(DeliveryOutcome.SKIPPED);
        verifyNoInteractions(xApiClient);
    }

    @Test
    @DisplayName("Unknown communication: the error propagates so the record is retried and dead-lettered")
    void unknownCommunication_Propagates() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL)).thenThrow(new NotFoundException("Communication", id));

        assertThatThrownBy(() -> deliveryService.deliver(CommunicationType.EMAIL, id, "evt-1", "email-consumer"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("Email: stored subject and body are sent; SENT recorded with recipient and message id")
    void email_MarksSent() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenReturn(Optional.of(claimed(id, CommunicationType.EMAIL, "Q3 Update", "Revenue grew 20%.")));
        when(emailSenderClient.send(RECIPIENT, "Q3 Update", "Revenue grew 20%.")).thenReturn("msg-123");

        assertThat(deliveryService.deliver(CommunicationType.EMAIL, id, "evt-1", "email-consumer"))
                .isEqualTo(DeliveryOutcome.SENT);
        verify(deliveryState).markSent(id, "evt-1", "email-consumer", RECIPIENT, DeliveryReceipt.real("msg-123"));
        verify(deliveryState, never()).markFailed(any(), anyString());
    }

    @Test
    @DisplayName("Email without a subject falls back to a filename-based subject")
    void email_SubjectFallback() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenReturn(Optional.of(claimed(id, CommunicationType.EMAIL, null, "Just a body")));
        when(emailSenderClient.send(RECIPIENT, "DocPilot Notification: q3.pdf", "Just a body")).thenReturn("msg-7");

        assertThat(deliveryService.deliver(CommunicationType.EMAIL, id, "evt-1", "email-consumer"))
                .isEqualTo(DeliveryOutcome.SENT);
    }

    @Test
    @DisplayName("Social: the body is posted; SENT recorded with platform, post id and the simulator label")
    void social_MarksSent() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.SOCIAL))
                .thenReturn(Optional.of(claimed(id, CommunicationType.SOCIAL, null, "Launch day! #DocPilot")));
        when(xApiClient.postTweet("Launch day! #DocPilot")).thenReturn(DeliveryReceipt.simulated("simulated-1"));

        assertThat(deliveryService.deliver(CommunicationType.SOCIAL, id, "evt-2", "social-consumer"))
                .isEqualTo(DeliveryOutcome.SENT);
        verify(deliveryState).markSent(id, "evt-2", "social-consumer", "X", DeliveryReceipt.simulated("simulated-1"));
    }

    @Test
    @DisplayName("Provider failure: FAILED recorded with the reason")
    void providerFailure_MarksFailed() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.EMAIL))
                .thenReturn(Optional.of(claimed(id, CommunicationType.EMAIL, "Hi", "Body")));
        when(emailSenderClient.send(anyString(), anyString(), anyString()))
                .thenThrow(new RuntimeException("SMTP connection refused"));

        assertThat(deliveryService.deliver(CommunicationType.EMAIL, id, "evt-1", "email-consumer"))
                .isEqualTo(DeliveryOutcome.FAILED);
        verify(deliveryState).markFailed(eq(id), contains("SMTP connection refused"));
        verify(deliveryState, never()).markSent(any(), any(), any(), any(), any());
    }
}
