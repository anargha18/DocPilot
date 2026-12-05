package com.docpilot.api.dto;

/**
 * Login/refresh result. The refresh token is not in the body: it is set as an HttpOnly cookie.
 *
 * @param expiresIn access token lifetime in seconds
 */
public record AuthResponse(String accessToken, String tokenType, long expiresIn, UserResponse user) {

    @Override
    public String toString() {
        return "AuthResponse[user=" + user + "]";
    }
}
