package com.docpilot.messaging.event;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.Instant;
import java.util.UUID;

/** One analysis attempt failed (Kafka retries it; the document stays FAILED once retries are exhausted). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString
@JsonIgnoreProperties(ignoreUnknown = true)
public class DocumentAnalysisFailedEvent implements DomainEvent {
    private UUID eventId;
    private UUID documentId;
    private String correlationId;
    private String reason;
    private Instant failedAt;
}
