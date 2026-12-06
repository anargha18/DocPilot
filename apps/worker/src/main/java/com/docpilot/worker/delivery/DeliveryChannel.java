package com.docpilot.worker.delivery;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;

/** One external delivery provider (SMTP, X). {@link DeliveryService} owns the shared claim/send/record flow. */
public interface DeliveryChannel {

    CommunicationType type();

    /** Where the communication goes (recipient address, platform name); stored on the communication. */
    String destination(Communication communication);

    /** Sends once (no retry) and returns the provider's message/post id, and whether it was simulated. */
    DeliveryReceipt send(Communication communication);

    CircuitBreaker circuitBreaker();

    TimeLimiter timeLimiter();
}
