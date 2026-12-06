package com.docpilot.ai.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

/** A citation as the model returns it. */
public record Citation(
        @JsonPropertyDescription("Id of the source that supports the statement, exactly as given, e.g. S2")
        @JsonProperty(required = true)
        String sourceId,

        @JsonPropertyDescription("A short exact quote (at most 25 words) copied from that source")
        @JsonProperty(required = true)
        String quote
) {
}
