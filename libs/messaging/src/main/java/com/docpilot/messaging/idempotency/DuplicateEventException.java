package com.docpilot.messaging.idempotency;

/** Thrown when an event was already handled by the same consumer. Consumers treat it as "skip", not as an error. */
public class DuplicateEventException extends RuntimeException {
    public DuplicateEventException(String eventId, String consumerName, Throwable cause) {
        super("Event [" + eventId + "] already processed by [" + consumerName + "]", cause);
    }
}
