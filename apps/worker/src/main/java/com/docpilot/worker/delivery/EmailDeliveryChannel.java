package com.docpilot.worker.delivery;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.worker.delivery.email.EmailSenderClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class EmailDeliveryChannel implements DeliveryChannel {

    private final EmailSenderClient emailSenderClient;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;
    private final String defaultRecipient;

    public EmailDeliveryChannel(EmailSenderClient emailSenderClient,
                                @Qualifier("emailCircuitBreaker") CircuitBreaker circuitBreaker,
                                @Qualifier("emailTimeLimiter") TimeLimiter timeLimiter,
                                @Value("${docpilot.delivery.email.default-recipient:team@docpilot.com}") String defaultRecipient) {
        this.emailSenderClient = emailSenderClient;
        this.circuitBreaker = circuitBreaker;
        this.timeLimiter = timeLimiter;
        this.defaultRecipient = defaultRecipient;
    }

    @Override
    public CommunicationType type() {
        return CommunicationType.EMAIL;
    }

    @Override
    public String destination(Communication communication) {
        return defaultRecipient;
    }

    @Override
    public DeliveryReceipt send(Communication communication) {
        String subject = communication.getSubject() != null && !communication.getSubject().isBlank()
                ? communication.getSubject() : "DocPilot Notification: " + communication.getDocument().getFilename();
        return DeliveryReceipt.real(emailSenderClient.send(defaultRecipient, subject, communication.getBody()));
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
