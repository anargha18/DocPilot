package com.docpilot.common.domain;

public enum CommunicationStatus {
    DRAFT,
    EDITED,
    APPROVED,
    REJECTED,
    /** External send in progress (guards against duplicate sends). */
    SENDING,
    SENT,
    FAILED
}

