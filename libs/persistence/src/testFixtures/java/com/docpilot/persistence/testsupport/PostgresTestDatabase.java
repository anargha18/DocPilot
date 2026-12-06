package com.docpilot.persistence.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Real PostgreSQL (pgvector image, same as production) for Spring integration tests (finding F-26: no more H2).
 *
 * <p>One container is shared by every test in the JVM; each Spring application context gets its <b>own fresh
 * database</b> inside it, migrated by Flyway on startup. Contexts therefore never see each other's rows, which is
 * what the old per-context H2 schema gave us, but with the real dialect, JSONB, pgvector and {@code SKIP LOCKED}.
 * Import it with {@code @Import(PostgresTestDatabase.class)}. Flyway must be enabled by the test profile
 * ({@code spring.flyway.enabled=true}): its on/off condition is evaluated before dynamic properties exist.
 */
@TestConfiguration(proxyBeanMethods = false)
public class PostgresTestDatabase {

    public static final String IMAGE = "pgvector/pgvector:0.8.7-pg18";

    private static final PostgreSQLContainer CONTAINER =
            new PostgreSQLContainer(DockerImageName.parse(IMAGE).asCompatibleSubstituteFor("postgres"));

    /** The shared container, started on first use. */
    public static synchronized PostgreSQLContainer container() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return CONTAINER;
    }

    /** Creates an empty database in the shared container and returns its JDBC URL. */
    public static String createDatabase() {
        PostgreSQLContainer container = container();
        String name = "test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = DriverManager.getConnection(container.getJdbcUrl(), container.getUsername(),
                container.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not create test database " + name, e);
        }
        return container.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + name + "$1");
    }

    @Bean
    DynamicPropertyRegistrar postgresTestDatabaseProperties() {
        String jdbcUrl = createDatabase();
        PostgreSQLContainer container = container();
        return registry -> {
            registry.add("spring.datasource.url", () -> jdbcUrl);
            registry.add("spring.datasource.username", container::getUsername);
            registry.add("spring.datasource.password", container::getPassword);
            registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        };
    }
}
