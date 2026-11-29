package com.docpilot.worker.delivery.email;

import com.docpilot.common.observability.DocPilotTracer;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Sends one email per call; retries are the Kafka error handler's job (finding F-09). */
@Slf4j
@Component
public class SmtpEmailSenderClient implements EmailSenderClient {

    private final JavaMailSender javaMailSender;
    private final ObjectProvider<DocPilotTracer> tracerProvider;
    private final String fromAddress;

    public SmtpEmailSenderClient(JavaMailSender javaMailSender,
                                 ObjectProvider<DocPilotTracer> tracerProvider,
                                 @Value("${docpilot.delivery.email.from:notifications@docpilot.com}") String fromAddress) {
        this.javaMailSender = javaMailSender;
        this.tracerProvider = tracerProvider;
        this.fromAddress = fromAddress;
    }

    @Override
    public String send(String to, String subject, String body) {
        String messageId = "msg-" + UUID.randomUUID();
        log.info("Sending SMTP email to [{}] with subject [{}] (messageId: {})", to, subject, messageId);
        try {
            MimeMessage message = javaMailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
            helper.setFrom(fromAddress);
            helper.setTo(to);
            helper.setSubject(subject);
            helper.setText(body != null ? body : "", false);

            DocPilotTracer tracer = tracerProvider.getIfAvailable();
            if (tracer != null) {
                tracer.recordExternalCall("smtp", "send_email", () -> javaMailSender.send(message));
            } else {
                javaMailSender.send(message);
            }
            log.info("Sent SMTP email [messageId: {}] to [{}]", messageId, to);
            return messageId;
        } catch (Exception e) {
            throw new RuntimeException("SMTP send failed: " + e.getMessage(), e);
        }
    }
}
