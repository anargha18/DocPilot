package com.docpilot.common.service;

import com.docpilot.common.observability.DocPilotTracer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Chunks document text, embeds it into the vector store ({@code document_chunks}), and runs similarity searches.
 * No in-process retries here (finding F-09): when called from a Kafka consumer, the consumer's error handler
 * retries the whole record.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentEmbeddingService {

    /** Metadata keys read by the {@code document_chunks} generated columns (migration V8). */
    public static final String DOCUMENT_ID = "documentId";
    public static final String CHUNK_INDEX = "chunkIndex";

    private final VectorStore vectorStore;
    private final ObjectProvider<DocPilotTracer> tracerProvider;
    private final TokenTextSplitter tokenTextSplitter = TokenTextSplitter.builder().build();

    /**
     * Replaces all chunks of a document: deletes existing chunks, then embeds and stores the new ones.
     * Idempotent per document, so Kafka retries and DLQ replays never leave duplicate chunks (finding F-06).
     */
    public List<Document> replaceChunks(UUID documentId, String filename, String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        Map<String, Object> metadata = new HashMap<>();
        metadata.put(DOCUMENT_ID, documentId.toString());
        if (filename != null) {
            metadata.put("filename", filename);
        }

        List<Document> chunks = tokenTextSplitter.apply(List.of(new Document(text, metadata)));
        for (int i = 0; i < chunks.size(); i++) {
            Map<String, Object> chunkMetadata = chunks.get(i).getMetadata();
            chunkMetadata.put(DOCUMENT_ID, documentId.toString());
            // document_chunks derives (document_id, chunk_index) from these keys: FK + UNIQUE per document
            chunkMetadata.put(CHUNK_INDEX, i);
            if (filename != null) {
                chunkMetadata.put("filename", filename);
            }
        }

        log.info("Replacing chunks for document [{}] with {} new chunks", documentId, chunks.size());
        traced("chunk_and_embed", () -> {
            vectorStore.delete(documentFilter(documentId));
            vectorStore.add(chunks);
            return null;
        });
        return chunks;
    }

    public List<Document> similaritySearch(String query, int topK) {
        SearchRequest searchRequest = SearchRequest.builder()
                .query(query)
                .topK(topK)
                .similarityThresholdAll()
                .build();
        return traced("similarity_search", () -> vectorStore.similaritySearch(searchRequest));
    }

    /** Similarity search restricted to one document's chunks. Returns an empty list if the search fails. */
    public List<Document> similaritySearchByDocument(UUID documentId, String query, int topK) {
        try {
            SearchRequest searchRequest = SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .filterExpression(documentFilter(documentId))
                    .similarityThresholdAll()
                    .build();
            List<Document> results = traced("similarity_search", () -> vectorStore.similaritySearch(searchRequest));
            return results != null ? results : List.of();
        } catch (RuntimeException e) {
            log.warn("Similarity search failed for document [{}]: {}", documentId, e.getMessage());
            return List.of();
        }
    }

    private static String documentFilter(UUID documentId) {
        return DOCUMENT_ID + " == '" + documentId + "'";
    }

    private <T> T traced(String operation, Supplier<T> call) {
        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return call.get();
        }
        try {
            return tracer.recordExternalCall("embedding", operation, call::get);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
