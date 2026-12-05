package com.docpilot.domain;

/**
 * Lifecycle of a communication.
 * <pre>
 * REQUESTED -> GENERATING -> DRAFT -> APPROVED -> SENDING -> SENT
 *                  |  ^         |                     |
 *                  v  |         v                     v
 *        GENERATION_FAILED   REJECTED               FAILED -> SENDING (retry)
 * </pre>
 * Generation runs asynchronously in the worker (Phase 4, F-05). {@code GENERATING -> GENERATING} is a Kafka redelivery,
 * {@code GENERATION_FAILED -> GENERATING} a Kafka retry and {@code GENERATION_FAILED -> REQUESTED} a user retry.
 * A user edit keeps the communication in DRAFT (it adds a revision).
 */
public enum CommunicationStatus {
    /** Waiting for the worker to generate the text. */
    REQUESTED,
    /** The worker is generating the text (repeatable: Kafka may redeliver). */
    GENERATING,
    /** Generation failed; Kafka retries it, or the user requests it again. */
    GENERATION_FAILED,
    DRAFT,
    APPROVED,
    REJECTED,
    /** External send in progress (guards against duplicate sends). Never resent automatically. */
    SENDING,
    SENT,
    FAILED;

    public boolean canTransitionTo(CommunicationStatus target) {
        return switch (this) {
            case REQUESTED -> target == GENERATING;
            case GENERATING -> target == GENERATING || target == DRAFT || target == GENERATION_FAILED;
            case GENERATION_FAILED -> target == GENERATING || target == REQUESTED || target == GENERATION_FAILED;
            case DRAFT -> target == APPROVED || target == REJECTED;
            case APPROVED, FAILED -> target == SENDING;
            case SENDING -> target == SENT || target == FAILED;
            case REJECTED, SENT -> false;
        };
    }

    public boolean isTerminal() {
        return this == REJECTED || this == SENT;
    }

    /** True while there is no text yet. */
    public boolean isAwaitingContent() {
        return this == REQUESTED || this == GENERATING || this == GENERATION_FAILED;
    }
}
