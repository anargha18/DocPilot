package com.docpilot.worker.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Real Postgres (with pgvector) and Kafka for worker integration tests, so they no longer
 * depend on a locally running Docker Compose stack (finding F-27).
 * {@link ServiceConnection} overrides the datasource and Kafka connection settings.
 */
@TestConfiguration(proxyBeanMethods = false)
public class WorkerTestcontainers {

    public static final String POSTGRES_IMAGE = "pgvector/pgvector:0.8.7-pg18";
    public static final String KAFKA_IMAGE = "apache/kafka:4.4.0";

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgresContainer() {
        return new PostgreSQLContainer(DockerImageName.parse(POSTGRES_IMAGE).asCompatibleSubstituteFor("postgres"));
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafkaContainer() {
        return new KafkaContainer(DockerImageName.parse(KAFKA_IMAGE));
    }
}
