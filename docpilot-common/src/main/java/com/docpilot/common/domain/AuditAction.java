package com.docpilot.common.domain;

/** What happened. Stored in {@code audit_events.action} (a CHECK constraint lists the same values). */
public enum AuditAction {
    DOCUMENT_UPLOADED,
    DOCUMENT_ANALYZED,
    DOCUMENT_ANALYSIS_FAILED,
    COMMUNICATION_GENERATED,
    COMMUNICATION_GENERATION_FAILED,
    COMMUNICATION_EDITED,
    COMMUNICATION_APPROVED,
    COMMUNICATION_REJECTED,
    COMMUNICATION_SENT,
    COMMUNICATION_DELIVERY_FAILED
}
