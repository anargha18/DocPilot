package com.docpilot.domain;

/** Why a refresh token stopped being valid. Stored in {@code refresh_tokens.revoked_reason}. */
public enum RefreshTokenRevocation {
    /** Exchanged for a new token (normal rotation). Presenting it again means it was copied: reuse. */
    ROTATED,
    /** The user logged out. */
    LOGOUT,
    /** A rotated token of the same family was presented again; the whole family was revoked. */
    REUSE_DETECTED,
    /** The account was disabled. */
    USER_DISABLED
}
