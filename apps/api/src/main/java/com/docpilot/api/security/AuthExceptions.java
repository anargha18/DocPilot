package com.docpilot.api.security;

/** Authentication and registration failures, mapped to HTTP statuses by the global exception handler. */
public final class AuthExceptions {

    private AuthExceptions() {
    }

    /** 401: the refresh token is missing, unknown, expired, revoked or was reused. */
    public static class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException(String reason) {
            super("Refresh token rejected: " + reason);
        }
    }

    /** 409: an account with this email exists. */
    public static class EmailAlreadyRegisteredException extends RuntimeException {
        public EmailAlreadyRegisteredException() {
            super("An account with this email already exists");
        }
    }

    /** 403: self-service registration is turned off. */
    public static class RegistrationDisabledException extends RuntimeException {
        public RegistrationDisabledException() {
            super("Registration is disabled");
        }
    }
}
