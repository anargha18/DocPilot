package com.docpilot.api.dto;

import java.util.List;

/** First SSE event: the current state, so a client never misses changes made before it subscribed. */
public record DocumentEventsSnapshot(DocumentResponse document, List<CommunicationResponse> communications) {
}
