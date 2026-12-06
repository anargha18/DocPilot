package com.docpilot.ai.generation;

/**
 * A citation that refers to a source that was really provided.
 *
 * @param verified the quote appears in that source (ignoring case, whitespace and quote characters)
 */
public record ValidatedCitation(String sourceId, int chunkIndex, String quote, boolean verified) {
}
