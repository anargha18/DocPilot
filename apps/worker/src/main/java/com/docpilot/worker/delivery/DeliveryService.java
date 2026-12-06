package com.docpilot.worker.delivery;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Delivery flow shared by all channels (finding F-16: email and social used to be ~90% copy-paste):
 * claim (APPROVED|FAILED → SENDING) → one provider call behind circuit breaker + timeout → record SENT or FAILED.
 */
@Slf4j
@Service
public class DeliveryService {

    private final DeliveryStateService deliveryState;
    private final ProtectedCallExecutor protectedCalls;
    private final Map<CommunicationType, DeliveryChannel> channels = new EnumMap<>(CommunicationType.class);

    public DeliveryService(DeliveryStateService deliveryState, ProtectedCallExecutor protectedCalls,
                           List<DeliveryChannel> channels) {
        this.deliveryState = deliveryState;
        this.protectedCalls = protectedCalls;
        channels.forEach(channel -> this.channels.put(channel.type(), channel));
    }

    public DeliveryOutcome deliver(CommunicationType type, UUID communicationId, String eventId, String consumerName) {
        DeliveryChannel channel = channels.get(type);
        if (channel == null) {
            throw new IllegalStateException("No delivery channel for " + type);
        }
        Optional<Communication> claimed;
        try {
            claimed = deliveryState.claimForSending(communicationId, type);
        } catch (OptimisticLockingFailureException e) {
            log.info("Communication [{}] was claimed concurrently by another consumer; skipping", communicationId);
            return DeliveryOutcome.SKIPPED;
        }
        if (claimed.isEmpty()) {
            return DeliveryOutcome.SKIPPED;
        }

        Communication communication = claimed.get();
        String destination = channel.destination(communication);
        try {
            DeliveryReceipt receipt = protectedCalls.call(channel.circuitBreaker(), channel.timeLimiter(),
                    () -> channel.send(communication));
            deliveryState.markSent(communicationId, eventId, consumerName, destination, receipt);
            return DeliveryOutcome.SENT;
        } catch (Exception ex) {
            String reason = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            log.error("{} delivery failed for communication [{}]: {}", type, communicationId, reason);
            deliveryState.markFailed(communicationId, reason);
            return DeliveryOutcome.FAILED;
        }
    }
}
