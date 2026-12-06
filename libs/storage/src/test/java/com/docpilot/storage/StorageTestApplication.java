package com.docpilot.storage;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "com.docpilot")
public class StorageTestApplication {
    public static void main(String[] args) {
        SpringApplication.run(StorageTestApplication.class, args);
    }
}
