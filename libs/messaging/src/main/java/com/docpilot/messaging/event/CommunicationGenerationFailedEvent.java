package com.docpilot.messaging.event;

import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.Instant;
import java.util.UUID;

/** One generation attempt failed (Kafka retries; the status stays GENERATION_FAILED once retries are exhausted). */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString
@JsonIgnoreProperties(ignoreUnknown = true)
public class CommunicationGenerationFailedEvent implements DomainEvent {
    private UUID eventId;
    private UUID documentId;
    private UUID communicationId;
    private String correlationId;
    private CommunicationType type;
    private CommunicationStatus status;
    private String reason;
    private int attempt;
    private Instant failedAt;
}
