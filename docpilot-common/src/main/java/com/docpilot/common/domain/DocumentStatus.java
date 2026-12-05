package com.docpilot.common.domain;

/**
 * Lifecycle of a document: {@code UPLOADED -> PROCESSING -> READY | FAILED}.
 * Communication states (draft, approved, sent) live on {@link Communication}, not here.
 */
public enum DocumentStatus {
    /** Stored; analysis has not started. */
    UPLOADED,
    /** Text extraction, embedding and AI analysis in progress (repeatable: Kafka may redeliver). */
    PROCESSING,
    /** Analysis finished; communications can be generated. Terminal. */
    READY,
    /** Analysis failed; a Kafka retry or DLQ replay may move it back to PROCESSING. */
    FAILED;

    public boolean canTransitionTo(DocumentStatus target) {
        return switch (this) {
            case UPLOADED -> target == PROCESSING || target == FAILED;
            case PROCESSING -> target == PROCESSING || target == READY || target == FAILED;
            case FAILED -> target == PROCESSING || target == FAILED;
            case READY -> false;
        };
    }
}
