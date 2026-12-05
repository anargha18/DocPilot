package com.docpilot.api.dto;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;

import java.time.Instant;
import java.util.UUID;

public record CommunicationResponse(
        UUID id,
        UUID documentId,
        CommunicationType type,
        /* Email subject; null for social posts */
        String subject,
        String body,
        CommunicationStatus status,
        int editCount,
        int deliveryAttempts,
        String destination,
        String externalId,
        String failureReason,
        Instant approvedAt,
        /* Id of the user who approved the draft */
        UUID approvedBy,
        Instant sentAt,
        String correlationId,
        Instant createdAt,
        Instant updatedAt
) {
    public static CommunicationResponse from(Communication comm) {
        return new CommunicationResponse(comm.getId(), comm.getDocumentId(), comm.getType(), comm.getSubject(),
                comm.getBody(), comm.getStatus(), comm.getEditCount(), comm.getDeliveryAttempts(),
                comm.getDestination(), comm.getExternalId(), comm.getFailureReason(), comm.getApprovedAt(),
                comm.getApprovedBy(), comm.getSentAt(), comm.getCorrelationId(), comm.getCreatedAt(), comm.getUpdatedAt());
    }
}
