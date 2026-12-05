package com.docpilot.worker;

import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.springframework.context.annotation.Import;
import com.docpilot.ai.DocumentAnalysisResult;
import com.docpilot.worker.delivery.email.SmtpEmailSenderClient;
import com.docpilot.worker.delivery.social.DefaultXApiClient;
import com.docpilot.worker.service.AiAnalysisService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.ActiveProfiles;

import jakarta.mail.internet.MimeMessage;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "docpilot.analysis-consumer.enabled=false",
        "docpilot.email-consumer.enabled=false",
        "docpilot.social-consumer.enabled=false",
        "docpilot.outbox.relay.enabled=false",
        "spring.kafka.bootstrap-servers=localhost:9092"
})
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
class ExternalCallRetryPolicyIntegrationTest {


    @MockitoBean
    private JavaMailSender javaMailSender;

    @Autowired
    private SmtpEmailSenderClient smtpEmailSenderClient;

    @Test
    @DisplayName("F-09: the SMTP client makes exactly one attempt; retries belong to the Kafka error handler")
    void smtpClientDoesNotRetryInternally() {
        AtomicInteger attempts = new AtomicInteger(0);
        when(javaMailSender.createMimeMessage()).thenReturn(mock(MimeMessage.class));
        doAnswer(invocation -> {
            attempts.incrementAndGet();
            throw new MailSendException("Temporary SMTP connection timeout");
        }).when(javaMailSender).send(any(MimeMessage.class));

        assertThatThrownBy(() -> smtpEmailSenderClient.send("test@docpilot.com", "Subject", "Body content"))
                .hasMessageContaining("SMTP send failed");

        assertThat(attempts.get()).isEqualTo(1);
        verify(javaMailSender, times(1)).send(any(MimeMessage.class));
    }
}
