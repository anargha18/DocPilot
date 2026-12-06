package com.docpilot.api.dto;

import com.docpilot.domain.DocumentAnalysis;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;

/**
 * The AI analysis of a document: summary, category and key facts.
 *
 * @param analyzedAt when the analysis was last written (re-analysis overwrites it)
 */
public record DocumentAnalysisResponse(
        String summary,
        @Nullable String category,
        List<String> keyFacts,
        Instant analyzedAt
) {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };

    public static DocumentAnalysisResponse from(DocumentAnalysis analysis, ObjectMapper objectMapper) {
        List<String> keyFacts = objectMapper.readValue(analysis.getKeyFactsJson(), STRING_LIST);
        return new DocumentAnalysisResponse(analysis.getSummary(), analysis.getCategory(),
                keyFacts != null ? keyFacts : List.of(), analysis.getUpdatedAt());
    }
}
