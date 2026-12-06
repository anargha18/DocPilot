package com.docpilot.messaging.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Enables {@code @Scheduled} in every DocPilot process (API and worker): the outbox relay and cleanup, and the
 * Kafka lag monitor. The relay is safe to run in several processes at once (rows are claimed with SKIP LOCKED).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
