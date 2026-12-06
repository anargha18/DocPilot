package com.docpilot.worker.delivery;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.worker.delivery.social.XApiClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

@Component
public class SocialDeliveryChannel implements DeliveryChannel {

    private final XApiClient xApiClient;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;

    public SocialDeliveryChannel(XApiClient xApiClient,
                                 @Qualifier("socialCircuitBreaker") CircuitBreaker circuitBreaker,
                                 @Qualifier("socialTimeLimiter") TimeLimiter timeLimiter) {
        this.xApiClient = xApiClient;
        this.circuitBreaker = circuitBreaker;
        this.timeLimiter = timeLimiter;
    }

    @Override
    public CommunicationType type() {
        return CommunicationType.SOCIAL;
    }

    @Override
    public String destination(Communication communication) {
        return "X";
    }

    @Override
    public DeliveryReceipt send(Communication communication) {
        return xApiClient.postTweet(communication.getBody());
    }

    @Override
    public CircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    @Override
    public TimeLimiter timeLimiter() {
        return timeLimiter;
    }
}
