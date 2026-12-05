package com.docpilot.persistence;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;

@SpringBootApplication(scanBasePackages = "com.docpilot")
@EntityScan(basePackages = "com.docpilot.domain")
public class PersistenceTestApplication {
    public static void main(String[] args) {
        SpringApplication.run(PersistenceTestApplication.class, args);
    }
}
