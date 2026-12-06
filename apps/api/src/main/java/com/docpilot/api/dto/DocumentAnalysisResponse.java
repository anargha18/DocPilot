package com.docpilot.api.dto;

import com.docpilot.domain.DocumentAnalysis;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The AI analysis of a document: summary, category and key facts.
 *
 * @param analyzedAt when the analysis was last written (re-analysis overwrites it)
 * @param provenance how it was produced; null for analyses written before Phase 7
 */
public record DocumentAnalysisResponse(
        String summary,
        @Nullable String category,
        List<String> keyFacts,
        Instant analyzedAt,
        @Nullable AnalysisProvenance provenance
) {
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() { };

    /**
     * @param strategy     SINGLE_PASS, or MAP_REDUCE for documents too large for one call
     * @param sectionCount sections analysed separately (1 for a single pass)
     * @param costUsd      null when no price is configured for the model
     */
    public record AnalysisProvenance(
            @Nullable String model,
            @Nullable String promptVersion,
            @Nullable String strategy,
            @Nullable Integer sectionCount,
            @Nullable Integer tokensIn,
            @Nullable Integer tokensOut,
            @Nullable Long latencyMs,
            @Nullable BigDecimal costUsd
    ) {
    }

    public static DocumentAnalysisResponse from(DocumentAnalysis analysis, ObjectMapper objectMapper) {
        List<String> keyFacts = objectMapper.readValue(analysis.getKeyFactsJson(), STRING_LIST);
        AnalysisProvenance provenance = analysis.getPromptVersion() == null ? null : new AnalysisProvenance(analysis.getModel(),
                analysis.getPromptVersion(), analysis.getStrategy(), analysis.getSectionCount(), analysis.getTokensIn(),
                analysis.getTokensOut(), analysis.getLatencyMs(), analysis.getCostUsd());
        return new DocumentAnalysisResponse(analysis.getSummary(), analysis.getCategory(),
                keyFacts != null ? keyFacts : List.of(), analysis.getUpdatedAt(), provenance);
    }
}
