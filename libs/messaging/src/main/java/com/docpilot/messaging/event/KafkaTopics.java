package com.docpilot.messaging.event;

import java.util.List;

/**
 * Topic names (ADR-0001 target flow, Phase 4):
 * {@code document.uploaded -> document.analyzed | document.analysis-failed},
 * {@code communication.requested -> communication.generated | communication.generation-failed},
 * {@code communication.approved -> communication.delivered | communication.failed}.
 * The record key is the aggregate id, so events of one document/communication stay ordered.
 */
public final class KafkaTopics {

    private KafkaTopics() {
        // utility class
    }

    public static final String DOCUMENT_UPLOADED = "document.uploaded";
    public static final String DOCUMENT_ANALYZED = "document.analyzed";
    public static final String DOCUMENT_ANALYSIS_FAILED = "document.analysis-failed";
    public static final String COMMUNICATION_REQUESTED = "communication.requested";
    public static final String COMMUNICATION_GENERATED = "communication.generated";
    public static final String COMMUNICATION_GENERATION_FAILED = "communication.generation-failed";
    public static final String COMMUNICATION_APPROVED = "communication.approved";
    public static final String COMMUNICATION_DELIVERED = "communication.delivered";
    public static final String COMMUNICATION_FAILED = "communication.failed";

    public static final String DLQ_SUFFIX = ".dlq";

    public static final List<String> ALL_MAIN_TOPICS = List.of(
            DOCUMENT_UPLOADED,
            DOCUMENT_ANALYZED,
            DOCUMENT_ANALYSIS_FAILED,
            COMMUNICATION_REQUESTED,
            COMMUNICATION_GENERATED,
            COMMUNICATION_GENERATION_FAILED,
            COMMUNICATION_APPROVED,
            COMMUNICATION_DELIVERED,
            COMMUNICATION_FAILED
    );

    /** Status-change topics streamed to clients over Server-Sent Events. */
    public static final List<String> STATUS_TOPICS = List.of(
            DOCUMENT_ANALYZED,
            DOCUMENT_ANALYSIS_FAILED,
            COMMUNICATION_REQUESTED,
            COMMUNICATION_GENERATED,
            COMMUNICATION_GENERATION_FAILED,
            COMMUNICATION_APPROVED,
            COMMUNICATION_DELIVERED,
            COMMUNICATION_FAILED
    );

    public static String dlqFor(String topic) {
        if (topic == null) {
            return null;
        }
        return topic + DLQ_SUFFIX;
    }
}
