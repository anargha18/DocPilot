package com.docpilot.messaging;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

@SpringBootApplication(scanBasePackages = "com.docpilot")
@EntityScan(basePackages = {"com.docpilot.domain", "com.docpilot.messaging"})
@EnableJpaRepositories(basePackages = {"com.docpilot.persistence", "com.docpilot.messaging"})
public class MessagingTestApplication {
    public static void main(String[] args) {
        SpringApplication.run(MessagingTestApplication.class, args);
    }
}
