package com.docpilot.common.ai;

/** The AI provider failed to produce content (after retries). Mapped to HTTP 502 by the API. */
public class AiGenerationException extends RuntimeException {
    public AiGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
