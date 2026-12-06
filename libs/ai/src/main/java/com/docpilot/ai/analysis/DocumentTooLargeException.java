package com.docpilot.ai.analysis;

/** The document exceeds {@code docpilot.ai.analysis.max-input-tokens}. Permanent: retrying cannot help. */
public class DocumentTooLargeException extends RuntimeException {

    public DocumentTooLargeException(int tokens, int maxTokens) {
        super("Document is too large to analyse: about " + tokens + " tokens (limit " + maxTokens + ")");
    }
}
