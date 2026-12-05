package com.docpilot.api.dto;

import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentStatus;

import java.time.Instant;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String filename,
        String storageKey,
        String contentType,
        Long fileSize,
        String checksumSha256,
        DocumentStatus status,
        String failureReason,
        String correlationId,
        Instant createdAt,
        Instant updatedAt
) {
    public static DocumentResponse from(Document doc) {
        return new DocumentResponse(doc.getId(), doc.getFilename(), doc.getStorageKey(), doc.getContentType(),
                doc.getFileSize(), doc.getChecksumSha256(), doc.getStatus(), doc.getFailureReason(),
                doc.getCorrelationId(), doc.getCreatedAt(), doc.getUpdatedAt());
    }
}
