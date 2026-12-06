package com.docpilot.ai.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** Structured social post (prompt {@code social}). */
public record SocialPost(
        @JsonPropertyDescription("The complete post including hashtags, at most 270 characters")
        @JsonProperty(required = true)
        String text,

        @JsonPropertyDescription("The sources supporting the facts used in the post")
        @JsonProperty(required = true)
        List<Citation> citations
) {
}
