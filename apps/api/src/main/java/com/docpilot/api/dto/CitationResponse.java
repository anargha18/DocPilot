package com.docpilot.api.dto;

/**
 * Evidence for a generated draft: a quote from one chunk of the source document.
 *
 * @param sourceId   label the model cited, {@code S<chunkIndex + 1>}
 * @param chunkIndex position of the chunk in the document
 * @param verified   the quote was found in that chunk (otherwise it is a paraphrase or wrong)
 */
public record CitationResponse(String sourceId, int chunkIndex, String quote, boolean verified) {
}
