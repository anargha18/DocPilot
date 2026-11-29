package com.docpilot.worker.service;

import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.worker.delivery.DeliveryOutcome;
import com.docpilot.worker.delivery.DeliveryStateService;
import com.docpilot.worker.delivery.ProtectedCallExecutor;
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

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SocialMediaServiceTest {

    @Mock
    private DeliveryStateService deliveryState;

    @Mock
    private XApiClient xApiClient;

    private ExecutorService executor;
    private SocialMediaService socialMediaService;

    @BeforeEach
    void setUp() {
        executor = Executors.newVirtualThreadPerTaskExecutor();
        socialMediaService = new SocialMediaService(deliveryState, new ProtectedCallExecutor(executor), xApiClient,
                CircuitBreaker.ofDefaults("social"), TimeLimiter.of(Duration.ofSeconds(5)));
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private static Communication claimed(UUID id, String content) {
        Document doc = Document.builder().filename("launch.txt").build();
        doc.setId(UUID.randomUUID());
        Communication comm = Communication.builder()
                .type(CommunicationType.SOCIAL)
                .status(CommunicationStatus.SENDING)
                .generatedContent(content)
                .document(doc)
                .build();
        comm.setId(id);
        return comm;
    }

    @Test
    @DisplayName("Nothing to claim: SKIPPED and no X API call")
    void nothingToClaim_Skipped() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.SOCIAL)).thenReturn(Optional.empty());

        assertThat(socialMediaService.deliver(id, "evt-2", "social-consumer")).isEqualTo(DeliveryOutcome.SKIPPED);
        verify(xApiClient, never()).postTweet(anyString());
    }

    @Test
    @DisplayName("Successful post: SENT recorded with destination X and the post id")
    void success_MarksSent() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.SOCIAL))
                .thenReturn(Optional.of(claimed(id, "Big launch today! #DocPilot")));
        when(xApiClient.postTweet("Big launch today! #DocPilot")).thenReturn("tweet-1");

        assertThat(socialMediaService.deliver(id, "evt-2", "social-consumer")).isEqualTo(DeliveryOutcome.SENT);
        verify(deliveryState).markSent(id, "evt-2", "social-consumer", "X", "tweet-1");
    }

    @Test
    @DisplayName("X API failure: FAILED recorded with the reason")
    void providerFailure_MarksFailed() {
        UUID id = UUID.randomUUID();
        when(deliveryState.claimForSending(id, CommunicationType.SOCIAL))
                .thenReturn(Optional.of(claimed(id, "Post")));
        when(xApiClient.postTweet(anyString())).thenThrow(new RuntimeException("X API 503"));

        assertThat(socialMediaService.deliver(id, "evt-2", "social-consumer")).isEqualTo(DeliveryOutcome.FAILED);
        verify(deliveryState).markFailed(eq(id), contains("X API 503"));
        verify(deliveryState, never()).markSent(any(), any(), any(), any(), any());
    }
}
