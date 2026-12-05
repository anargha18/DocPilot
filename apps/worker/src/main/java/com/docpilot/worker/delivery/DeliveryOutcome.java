package com.docpilot.worker.delivery;

public enum DeliveryOutcome {
    /** The message was sent by this call. */
    SENT,
    /** Nothing to do: already sent, in progress elsewhere, not approved, or a different channel. */
    SKIPPED,
    /** The provider call failed; the communication is FAILED and the Kafka record should be retried. */
    FAILED
}
