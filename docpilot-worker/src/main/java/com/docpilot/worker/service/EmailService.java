package com.docpilot.worker.service;

import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.worker.delivery.DeliveryOutcome;
import com.docpilot.worker.delivery.DeliveryStateService;
import com.docpilot.worker.delivery.ProtectedCallExecutor;
import com.docpilot.worker.delivery.email.EmailSenderClient;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.timelimiter.TimeLimiter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/** Email channel: claim → send through SMTP (circuit breaker + timeout) → record SENT or FAILED. */
@Slf4j
@Service
public class EmailService {

    private final DeliveryStateService deliveryState;
    private final ProtectedCallExecutor protectedCalls;
    private final EmailSenderClient emailSenderClient;
    private final CircuitBreaker circuitBreaker;
    private final TimeLimiter timeLimiter;
    private final String defaultRecipient;

    public EmailService(DeliveryStateService deliveryState,
                        ProtectedCallExecutor protectedCalls,
                        EmailSenderClient emailSenderClient,
                        @Qualifier("emailCircuitBreaker") CircuitBreaker circuitBreaker,
                        @Qualifier("emailTimeLimiter") TimeLimiter timeLimiter,
                        @Value("${docpilot.delivery.email.default-recipient:team@docpilot.com}") String defaultRecipient) {
        this.deliveryState = deliveryState;
        this.protectedCalls = protectedCalls;
        this.emailSenderClient = emailSenderClient;
        this.circuitBreaker = circuitBreaker;
        this.timeLimiter = timeLimiter;
        this.defaultRecipient = defaultRecipient;
    }

    public DeliveryOutcome deliver(UUID communicationId, String eventId, String consumerName) {
        Optional<Communication> claimed;
        try {
            claimed = deliveryState.claimForSending(communicationId, CommunicationType.EMAIL);
        } catch (OptimisticLockingFailureException e) {
            log.info("Communication [{}] was claimed concurrently by another consumer; skipping", communicationId);
            return DeliveryOutcome.SKIPPED;
        }
        if (claimed.isEmpty()) {
            return DeliveryOutcome.SKIPPED;
        }

        Communication comm = claimed.get();
        String content = comm.getEffectiveContent();
        String subject = parseSubject(content, comm.getDocument().getFilename());
        String body = parseBody(content);
        try {
            String messageId = protectedCalls.call(circuitBreaker, timeLimiter,
                    () -> emailSenderClient.send(defaultRecipient, subject, body));
            deliveryState.markSent(communicationId, eventId, consumerName, defaultRecipient, messageId);
            return DeliveryOutcome.SENT;
        } catch (Exception ex) {
            String reason = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
            log.error("Email delivery failed for communication [{}]: {}", communicationId, reason);
            deliveryState.markFailed(communicationId, reason);
            return DeliveryOutcome.FAILED;
        }
    }

    static String parseSubject(String content, String fallbackFilename) {
        if (content != null) {
            for (String line : content.lines().toList()) {
                String trimmed = line.trim();
                if (trimmed.startsWith("Subject:")) {
                    return trimmed.substring("Subject:".length()).trim();
                }
            }
        }
        return "DocPilot Notification: " + fallbackFilename;
    }

    static String parseBody(String content) {
        if (content == null) {
            return "";
        }
        StringBuilder body = new StringBuilder();
        boolean subjectSkipped = false;
        for (String line : content.lines().toList()) {
            if (!subjectSkipped && line.trim().startsWith("Subject:")) {
                subjectSkipped = true;
                continue;
            }
            body.append(line).append("\n");
        }
        return body.toString().trim();
    }
}
