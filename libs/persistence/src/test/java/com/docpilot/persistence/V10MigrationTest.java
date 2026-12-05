package com.docpilot.persistence;

import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V10 on a database that already has documents (upgrade path from Phase 4). */
class V10MigrationTest {

    @Test
    @DisplayName("Existing documents are assigned to a disabled legacy owner that cannot log in; owner_id becomes NOT NULL")
    void legacyDocumentsGetAPlaceholderOwner() {
        String url = PostgresTestDatabase.createDatabase();
        var container = PostgresTestDatabase.container();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, container.getUsername(), container.getPassword());
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").target("9").load().migrate();
        UUID documentId = UUID.randomUUID();
        jdbc.update("INSERT INTO documents (id, filename, storage_key, content_type, file_size, status) "
                + "VALUES (?, 'old.txt', 'documents/old.txt', 'text/plain', 10, 'READY')", documentId);

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        Map<String, Object> owner = jdbc.queryForMap("SELECT u.email, u.enabled, u.password_hash FROM documents d "
                + "JOIN users u ON u.id = d.owner_id WHERE d.id = ?", documentId);
        assertThat(owner.get("email")).isEqualTo("legacy-owner@docpilot.invalid");
        assertThat(owner.get("enabled")).isEqualTo(false);
        assertThat((String) owner.get("password_hash")).doesNotStartWith("{bcrypt}$2");
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns "
                + "WHERE table_name = 'documents' AND column_name = 'owner_id'", String.class)).isEqualTo("NO");
    }

    @Test
    @DisplayName("A fresh database gets no placeholder account")
    void freshDatabaseHasNoUsers() {
        String url = PostgresTestDatabase.createDatabase();
        var container = PostgresTestDatabase.container();
        DriverManagerDataSource dataSource = new DriverManagerDataSource(url, container.getUsername(), container.getPassword());

        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();

        assertThat(new JdbcTemplate(dataSource).queryForObject("SELECT count(*) FROM users", Integer.class)).isZero();
    }
}
