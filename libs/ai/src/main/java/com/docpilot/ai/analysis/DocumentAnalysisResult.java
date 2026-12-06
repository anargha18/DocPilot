package com.docpilot.ai.analysis;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.LinkedHashSet;
import java.util.List;

/** Structured analysis of a whole document (prompt {@code analysis} or {@code analysis-merge}). */
public record DocumentAnalysisResult(
        @JsonPropertyDescription("Executive summary of the document in 2 to 4 sentences, using only facts stated in it")
        @JsonProperty(required = true)
        String summary,

        @JsonPropertyDescription("The purpose, audience and background of the document in one or two sentences")
        @JsonProperty(required = true)
        String context,

        @JsonPropertyDescription("The best matching document category")
        @JsonProperty(required = true)
        DocumentCategory category,

        @JsonPropertyDescription("Up to 10 key facts, figures, dates or decisions, each copied or closely paraphrased from the document")
        @JsonProperty(required = true)
        List<String> keyFacts
) {
    static final int MAX_KEY_FACTS = 12;

    /** Trims, drops blanks and duplicates, caps the fact count; rejects an empty summary. */
    public DocumentAnalysisResult normalized() {
        if (summary == null || summary.isBlank()) {
            throw new IllegalStateException("The model returned an analysis without a summary");
        }
        LinkedHashSet<String> facts = new LinkedHashSet<>();
        if (keyFacts != null) {
            keyFacts.stream().filter(f -> f != null && !f.isBlank()).map(String::strip).forEach(facts::add);
        }
        return new DocumentAnalysisResult(summary.strip(), context != null ? context.strip() : "",
                category != null ? category : DocumentCategory.OTHER,
                facts.stream().limit(MAX_KEY_FACTS).toList());
    }
}
