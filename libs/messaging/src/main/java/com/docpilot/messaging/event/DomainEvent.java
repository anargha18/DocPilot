package com.docpilot.messaging.event;

import java.util.UUID;

/** Common fields of every event payload (the event id equals the outbox row id and the X-Event-Id header). */
public interface DomainEvent {
    UUID getEventId();

    UUID getDocumentId();

    String getCorrelationId();
}
