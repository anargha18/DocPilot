package com.docpilot.persistence.testsupport;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * Base class for library integration tests on PostgreSQL. Each library module has its own
 * {@code @SpringBootApplication} test class at its root package, which {@link SpringBootTest} finds.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
public abstract class PostgresIntegrationTest {
}
