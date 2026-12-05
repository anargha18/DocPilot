package com.docpilot.api.controller;

import com.docpilot.api.dto.AuthResponse;
import com.docpilot.api.dto.LoginRequest;
import com.docpilot.api.dto.RegisterRequest;
import com.docpilot.api.dto.UserResponse;
import com.docpilot.api.security.AuthExceptions.InvalidRefreshTokenException;
import com.docpilot.api.security.AuthService;
import com.docpilot.api.security.AuthenticatedUser;
import com.docpilot.api.security.RefreshTokenCookie;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/auth")
@Tag(name = "Authentication", description = "Accounts, login, token refresh (rotating HttpOnly cookie) and logout")
public class AuthController {

    private final AuthService authService;
    private final RefreshTokenCookie refreshTokenCookie;

    public AuthController(AuthService authService, RefreshTokenCookie refreshTokenCookie) {
        this.authService = authService;
        this.refreshTokenCookie = refreshTokenCookie;
    }

    @Operation(summary = "Register an account", description = "Creates a USER account. Password: 12 to 72 bytes.")
    @SecurityRequirements
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Created"),
            @ApiResponse(responseCode = "400", description = "Invalid email or password policy violated"),
            @ApiResponse(responseCode = "403", description = "Registration is disabled"),
            @ApiResponse(responseCode = "409", description = "Email already registered"),
            @ApiResponse(responseCode = "429", description = "Too many requests from this address")
    })
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(UserResponse.from(authService.register(request.email(), request.password(), request.displayName())));
    }

    @Operation(summary = "Log in",
            description = "Returns a short-lived access token (use as `Authorization: Bearer <token>`) and sets the "
                    + "refresh token as an HttpOnly cookie scoped to /api/v1/auth.")
    @SecurityRequirements
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Logged in"),
            @ApiResponse(responseCode = "401", description = "Invalid email or password"),
            @ApiResponse(responseCode = "429", description = "Too many attempts")
    })
    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return withTokens(authService.login(request.email(), request.password()));
    }

    @Operation(summary = "Refresh the access token",
            description = "Reads the refresh token cookie, rotates it (the old one stops working) and returns a new "
                    + "access token. Reusing an old refresh token ends the whole session.")
    @SecurityRequirements
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "New tokens"),
            @ApiResponse(responseCode = "401", description = "Missing, expired, revoked or reused refresh token")
    })
    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(HttpServletRequest request) {
        try {
            return withTokens(authService.refresh(refreshTokenCookie.read(request).orElse(null)));
        } catch (InvalidRefreshTokenException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.clear().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("timestamp", Instant.now(), "status", 401, "error", "Unauthorized",
                            "message", "Session expired; please log in again"));
        }
    }

    @Operation(summary = "Log out", description = "Revokes the session of the refresh token cookie and clears it. "
            + "Access tokens already issued stay valid until they expire (at most 15 minutes by default).")
    @SecurityRequirements
    @ApiResponse(responseCode = "204", description = "Logged out")
    @PostMapping("/logout")
    public ResponseEntity<Void> logout(HttpServletRequest request) {
        authService.logout(refreshTokenCookie.read(request).orElse(null));
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.clear().toString())
                .build();
    }

    @Operation(summary = "Current user", security = @SecurityRequirement(name = "BearerAuth"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The authenticated account"),
            @ApiResponse(responseCode = "401", description = "Missing or expired access token")
    })
    @GetMapping("/me")
    public UserResponse me(AuthenticatedUser user) {
        return UserResponse.from(authService.currentUser(user.id()));
    }

    private ResponseEntity<AuthResponse> withTokens(AuthService.AuthResult result) {
        long expiresIn = Math.max(0, Duration.between(Instant.now(), result.accessToken().expiresAt()).toSeconds());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshTokenCookie.create(result.refreshToken()).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new AuthResponse(result.accessToken().value(), "Bearer", expiresIn,
                        UserResponse.from(result.user())));
    }
}
