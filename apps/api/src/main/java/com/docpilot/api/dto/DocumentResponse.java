package com.docpilot.api.dto;

import org.jspecify.annotations.Nullable;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;

import java.time.Instant;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String filename,
        String contentType,
        Long fileSize,
        @Nullable String checksumSha256,
        DocumentStatus status,
        @Nullable String failureReason,
        @Nullable String correlationId,
        Instant createdAt,
        Instant updatedAt
) {
    public static DocumentResponse from(Document doc) {
        return new DocumentResponse(doc.getId(), doc.getFilename(), doc.getContentType(),
                doc.getFileSize(), doc.getChecksumSha256(), doc.getStatus(), doc.getFailureReason(),
                doc.getCorrelationId(), doc.getCreatedAt(), doc.getUpdatedAt());
    }
}
