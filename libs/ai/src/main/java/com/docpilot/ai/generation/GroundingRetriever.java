package com.docpilot.ai.generation;

import com.docpilot.ai.AiProperties;
import com.docpilot.ai.DocumentEmbeddingService;
import com.docpilot.ai.text.TokenCounter;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Picks the document chunks a draft is grounded in (finding F-19: retrieval used one query built from the summary,
 * so it mostly returned what the summary already said).
 *
 * <ul>
 *   <li>Small document (all chunks fit {@code whole-document-max-tokens}): every chunk, in document order.</li>
 *   <li>Larger document: one retrieval query per key fact plus the summary, {@code per-query-top-k} chunks each,
 *       interleaved by rank and deduplicated, at most {@code max-sources}, then put back in document order.</li>
 * </ul>
 */
public class GroundingRetriever {

    /** Larger than any small document's chunk count, below pgvector's HNSW candidate list (ef_search = 40). */
    static final int BROAD_TOP_K = 40;

    private final DocumentEmbeddingService embeddings;
    private final TokenCounter tokenCounter;
    private final AiProperties.Generation limits;

    public GroundingRetriever(DocumentEmbeddingService embeddings, TokenCounter tokenCounter,
                              AiProperties.Generation limits) {
        this.embeddings = embeddings;
        this.tokenCounter = tokenCounter;
        this.limits = limits;
    }

    public List<GroundingSource> sources(UUID documentId, String summary, List<String> keyFacts) {
        String summaryQuery = summary != null && !summary.isBlank() ? summary : "key facts and decisions";
        List<Document> broad = embeddings.similaritySearchByDocument(documentId, summaryQuery, BROAD_TOP_K);
        if (broad.isEmpty()) {
            return List.of();
        }
        int totalTokens = broad.stream().mapToInt(d -> tokenCounter.count(d.getText())).sum();
        if (broad.size() < BROAD_TOP_K && totalTokens <= limits.getWholeDocumentMaxTokens()) {
            return toSources(broad);
        }

        List<List<Document>> rankedLists = new ArrayList<>();
        rankedLists.add(broad.subList(0, Math.min(limits.getPerQueryTopK(), broad.size())));
        if (keyFacts != null) {
            keyFacts.stream().filter(f -> f != null && !f.isBlank()).limit(limits.getMaxFactQueries())
                    .forEach(fact -> rankedLists.add(
                            embeddings.similaritySearchByDocument(documentId, fact, limits.getPerQueryTopK())));
        }
        Map<Integer, Document> picked = new LinkedHashMap<>();
        for (int rank = 0; rank < limits.getPerQueryTopK() && picked.size() < limits.getMaxSources(); rank++) {
            for (List<Document> list : rankedLists) {
                if (rank < list.size() && picked.size() < limits.getMaxSources()) {
                    Document doc = list.get(rank);
                    picked.putIfAbsent(chunkIndex(doc, -1 - picked.size()), doc);
                }
            }
        }
        return toSources(new ArrayList<>(picked.values()));
    }

    private static List<GroundingSource> toSources(List<Document> documents) {
        List<GroundingSource> sources = new ArrayList<>();
        for (int i = 0; i < documents.size(); i++) {
            Document doc = documents.get(i);
            sources.add(GroundingSource.of(chunkIndex(doc, i), doc.getText()));
        }
        sources.sort(Comparator.comparingInt(GroundingSource::chunkIndex));
        return List.copyOf(sources);
    }

    private static int chunkIndex(Document doc, int fallback) {
        Object value = doc.getMetadata().get(DocumentEmbeddingService.CHUNK_INDEX);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
