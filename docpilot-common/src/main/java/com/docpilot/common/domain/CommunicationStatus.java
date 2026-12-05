package com.docpilot.common.domain;

/**
 * Lifecycle of a communication: {@code DRAFT -> APPROVED -> SENDING -> SENT | FAILED}, or {@code DRAFT -> REJECTED}.
 * A user edit keeps the communication in DRAFT (it adds a revision). {@code FAILED -> SENDING} is a delivery retry.
 */
public enum CommunicationStatus {
    DRAFT,
    APPROVED,
    REJECTED,
    /** External send in progress (guards against duplicate sends). Never resent automatically. */
    SENDING,
    SENT,
    FAILED;

    public boolean canTransitionTo(CommunicationStatus target) {
        return switch (this) {
            case DRAFT -> target == APPROVED || target == REJECTED;
            case APPROVED, FAILED -> target == SENDING;
            case SENDING -> target == SENT || target == FAILED;
            case REJECTED, SENT -> false;
        };
    }

    public boolean isTerminal() {
        return this == REJECTED || this == SENT;
    }
}
