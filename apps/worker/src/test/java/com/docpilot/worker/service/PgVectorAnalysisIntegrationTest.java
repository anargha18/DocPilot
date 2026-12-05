package com.docpilot.worker.service;

import com.docpilot.persistence.DocumentRepository;
import com.docpilot.ai.DocumentEmbeddingService;
import com.docpilot.domain.testsupport.DomainFixtures;
import com.docpilot.worker.support.WorkerTestcontainers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Spring AI PgVectorStore against the real {@code document_chunks} table (migration V8): schema validation on,
 * chunks owned by a document (FK + cascade), one row per (document, chunk_index).
 */
@SpringBootTest(properties = {
        "spring.ai.vectorstore.type=pgvector",
        "spring.ai.vectorstore.pgvector.initialize-schema=false",
        "spring.ai.vectorstore.pgvector.schema-validation=true",
        "docpilot.ai.mock=true",
        "docpilot.dummy-consumer.enabled=false",
        "docpilot.analysis-consumer.enabled=false",
        "docpilot.outbox.relay.enabled=false"
})
@ActiveProfiles("test") // enables Flyway: the worker does not migrate in production (F-14)
@Import(WorkerTestcontainers.class)
class PgVectorAnalysisIntegrationTest {

    private static final String CONTENT = """
            DocPilot is an event-driven AI platform built with Spring Boot, Apache Kafka,
            PostgreSQL with pgvector for semantic retrieval, Redis for rate limiting, and S3 for object storage.
            The system analyzes uploaded organizational documents and auto-generates ready-to-send communications.
            The RAG pipeline retrieves relevant document chunks based on vector cosine similarity stored in PostgreSQL.
            """;

    @Autowired
    private DocumentEmbeddingService documentEmbeddingService;

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID newDocument() {
        return documentRepository.save(DomainFixtures.uploadedDocument("docpilot-architecture.txt")).getId();
    }

    private int chunkCount(UUID documentId) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM document_chunks WHERE document_id = ?",
                Integer.class, documentId);
        return count != null ? count : 0;
    }

    @Test
    @DisplayName("Content is chunked and embedded into document_chunks, and similarity search returns relevant chunks")
    void shouldChunkEmbedIntoPgVectorAndPerformSimilaritySearch() {
        UUID docId = newDocument();

        List<Document> chunks = documentEmbeddingService.replaceChunks(docId, "docpilot-architecture.txt", CONTENT);
        assertThat(chunks).isNotEmpty();

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT chunk_index, content, embedding IS NOT NULL AS has_vector FROM document_chunks "
                        + "WHERE document_id = ? ORDER BY chunk_index", docId);
        assertThat(rows).hasSize(chunks.size());
        assertThat(rows.get(0).get("chunk_index")).isEqualTo(0);
        assertThat(rows.get(0).get("has_vector")).isEqualTo(true);
        assertThat((String) rows.get(0).get("content")).contains("DocPilot");

        String query = "event-driven AI platform with Kafka and pgvector";
        List<Document> searchResults = documentEmbeddingService.similaritySearch(query, 3);
        assertThat(searchResults).isNotEmpty();
        assertThat(searchResults.get(0).getMetadata()).containsKey("documentId");

        List<Document> docFilteredResults = documentEmbeddingService.similaritySearchByDocument(docId, query, 3);
        assertThat(docFilteredResults).isNotEmpty()
                .allSatisfy(d -> assertThat(d.getMetadata().get("documentId")).isEqualTo(docId.toString()));
    }

    @Test
    @DisplayName("F-06: re-processing replaces a document's chunks instead of duplicating them")
    void replaceChunksIsIdempotentPerDocument() {
        UUID docId = newDocument();

        documentEmbeddingService.replaceChunks(docId, "a.txt", CONTENT);
        int first = chunkCount(docId);
        documentEmbeddingService.replaceChunks(docId, "a.txt", CONTENT);

        assertThat(chunkCount(docId)).isEqualTo(first).isPositive();
    }

    @Test
    @DisplayName("Chunks must belong to an existing document and are deleted with it")
    void chunksAreOwnedByTheirDocument() {
        assertThatThrownBy(() -> documentEmbeddingService.replaceChunks(UUID.randomUUID(), "orphan.txt", CONTENT))
                .isInstanceOf(DataIntegrityViolationException.class);

        UUID docId = newDocument();
        documentEmbeddingService.replaceChunks(docId, "a.txt", CONTENT);
        assertThat(chunkCount(docId)).isPositive();

        documentRepository.deleteById(docId);

        assertThat(chunkCount(docId)).isZero();
    }
}
