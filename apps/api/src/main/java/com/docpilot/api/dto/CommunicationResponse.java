package com.docpilot.api.dto;

import org.jspecify.annotations.Nullable;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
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
        /* True when the delivery went to the X simulator: nothing was published (F-20) */
        boolean deliverySimulated,
        /* Model and prompt version that generated the text; null before generation or before Phase 7 */
        @Nullable String model,
        @Nullable String promptVersion,
        /* Evidence for the generated text (revision 1); still shown after an edit */
        List<CitationResponse> citations,
        @Nullable String correlationId,
        Instant createdAt,
        Instant updatedAt
) {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final TypeReference<List<CitationResponse>> CITATIONS = new TypeReference<>() { };

    public static CommunicationResponse from(Communication comm) {
        return new CommunicationResponse(comm.getId(), comm.getDocumentId(), comm.getType(), comm.getSubject(),
                comm.getBody(), comm.getStatus(), comm.getEditCount(), comm.getDeliveryAttempts(),
                comm.getDestination(), comm.getExternalId(), comm.getFailureReason(), comm.getApprovedAt(),
                comm.getApprovedBy(), comm.getSentAt(), comm.isDeliverySimulated(), comm.getModel(),
                comm.getPromptVersion(), citations(comm.getCitationsJson()), comm.getCorrelationId(),
                comm.getCreatedAt(), comm.getUpdatedAt());
    }

    private static List<CitationResponse> citations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        List<CitationResponse> citations = JSON.readValue(json, CITATIONS);
        return citations != null ? citations : List.of();
    }
}
