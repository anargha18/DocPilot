package com.docpilot.ai.generation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/** Structured email (prompt {@code email}): no more parsing a "Subject:" line out of free text (F-19). */
public record EmailDraft(
        @JsonPropertyDescription("Subject line, at most 120 characters, no 'Subject:' prefix")
        @JsonProperty(required = true)
        String subject,

        @JsonPropertyDescription("Plain-text email body: greeting, key points, next steps, sign-off")
        @JsonProperty(required = true)
        String body,

        @JsonPropertyDescription("The sources supporting the facts used in the email")
        @JsonProperty(required = true)
        List<Citation> citations
) {
}
