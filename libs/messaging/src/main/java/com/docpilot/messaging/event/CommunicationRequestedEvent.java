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

/** A communication was requested; the worker generates its text. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString
@JsonIgnoreProperties(ignoreUnknown = true)
public class CommunicationRequestedEvent implements DomainEvent {
    private UUID eventId;
    private UUID documentId;
    private UUID communicationId;
    private String correlationId;
    private CommunicationType type;
    private String tone;
    private String targetPlatform;
    private CommunicationStatus status;
    private Instant requestedAt;
}
