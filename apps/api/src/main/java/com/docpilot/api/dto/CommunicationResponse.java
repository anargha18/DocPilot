package com.docpilot.api.dto;

import org.jspecify.annotations.Nullable;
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
        @Nullable String subject,
        @Nullable String body,
        CommunicationStatus status,
        int editCount,
        int deliveryAttempts,
        @Nullable String destination,
        @Nullable String externalId,
        @Nullable String failureReason,
        @Nullable Instant approvedAt,
        /* Id of the user who approved the draft */
        @Nullable UUID approvedBy,
        @Nullable Instant sentAt,
        @Nullable String correlationId,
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
