package com.docpilot.ai.analysis;

import com.docpilot.ai.AiUsage;

/**
 * The analysis plus how it was produced.
 *
 * @param strategy     {@link #SINGLE_PASS} or {@link #MAP_REDUCE}
 * @param sectionCount sections analysed in the map step (1 for a single pass)
 * @param inputTokens  estimated tokens of the document text
 * @param usage        totals over every call of this analysis
 */
public record AnalysisOutcome(DocumentAnalysisResult result, String strategy, int sectionCount, int inputTokens,
                              AiUsage usage) {
    public static final String SINGLE_PASS = "SINGLE_PASS";
    public static final String MAP_REDUCE = "MAP_REDUCE";
}
