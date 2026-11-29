package com.docpilot.worker.service;

import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.worker.delivery.DeliveryOutcome;
import com.docpilot.worker.delivery.DeliveryStateService;
import com.docpilot.worker.delivery.ProtectedCallExecutor;
import com.docpilot.worker.delivery.social.XApiClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/** Social channel: claim → post to X (circuit breaker + timeout) → record SENT or FAILED. */
@Slf4j
@Service
public class SocialMediaService {

    private final DeliveryStateService deliveryState;
    private final ProtectedCallExecutor protectedCalls;
    private final XApiClient xApiClient;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;

    public SocialMediaService(DeliveryStateService deliveryState,
                              ProtectedCallExecutor protectedCalls,
                              XApiClient xApiClient,
                              @Qualifier("socialCircuitBreaker") CircuitBreaker circuitBreaker,
                              @Qualifier("socialTimeLimiter") TimeLimiter timeLimiter) {
        this.deliveryState = deliveryState;
        this.protectedCalls = protectedCalls;
        this.xApiClient = xApiClient;
        this.circuitBreaker = circuitBreaker;
        this.timeLimiter = timeLimiter;
    }

    public DeliveryOutcome deliver(UUID communicationId, String eventId, String consumerName) {
        Optional<Communication> claimed;
        try {
            claimed = deliveryState.claimForSending(communicationId, CommunicationType.SOCIAL);
        } catch (OptimisticLockingFailureException e) {
            log.info("Communication [{}] was claimed concurrently by another consumer; skipping", communicationId);
            return DeliveryOutcome.SKIPPED;
        }
        if (claimed.isEmpty()) {
            return DeliveryOutcome.SKIPPED;
        }

        String content = claimed.get().getEffectiveContent();
        try {
            String postId = protectedCalls.call(circuitBreaker, timeLimiter, () -> xApiClient.postTweet(content));
            deliveryState.markSent(communicationId, eventId, consumerName, "X", postId);
            return DeliveryOutcome.SENT;
        } catch (Exception ex) {
            String reason = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            log.error("Social media delivery failed for communication [{}]: {}", communicationId, reason);
            deliveryState.markFailed(communicationId, reason);
            return DeliveryOutcome.FAILED;
        }
    }
}
