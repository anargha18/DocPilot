package com.docpilot.common.domain;

/**
 * A domain operation is not allowed in the aggregate's current state (for example approving a rejected
 * communication). Extends {@link IllegalStateException}, which the API maps to HTTP 409.
 */
public class InvalidStateTransitionException extends IllegalStateException {

    public InvalidStateTransitionException(String message) {
        super(message);
    }

    public static InvalidStateTransitionException of(String aggregate, Object id, Enum<?> from, Enum<?> to) {
        return new InvalidStateTransitionException(aggregate + " [" + id + "] cannot move from " + from + " to " + to);
    }
}
