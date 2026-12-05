package com.docpilot.api.dto;

import com.docpilot.domain.CommunicationRevision;
import com.docpilot.domain.RevisionSource;

import java.time.Instant;

public record CommunicationRevisionResponse(
        int revisionNumber,
        RevisionSource source,
        String subject,
        String body,
        Instant createdAt
) {
    public static CommunicationRevisionResponse from(CommunicationRevision revision) {
        return new CommunicationRevisionResponse(revision.getRevisionNumber(), revision.getSource(),
                revision.getSubject(), revision.getBody(), revision.getCreatedAt());
    }
}
