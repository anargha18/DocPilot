package com.docpilot.ai.analysis;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** Map step output for one section of a large document (prompt {@code analysis-section}). */
public record SectionNotes(
        @JsonPropertyDescription("What this section says, in 1 to 3 sentences")
        @JsonProperty(required = true)
        String summary,

        @JsonPropertyDescription("Up to 8 key facts, figures, dates or decisions stated in this section")
        @JsonProperty(required = true)
        List<String> keyFacts
) {
}
