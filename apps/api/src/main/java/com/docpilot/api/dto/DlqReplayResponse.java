package com.docpilot.api.dto;

/**
 * Result of a DLQ replay.
 *
 * @param targetTopic the topic the messages were sent to, or {@code auto-resolved} (each message's original topic)
 */
public record DlqReplayResponse(String status, String dlqTopic, String targetTopic, int replayedCount) {
}
