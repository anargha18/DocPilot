package com.docpilot.api.security;

import com.docpilot.api.ratelimit.RateLimitExceededException;
import com.docpilot.api.ratelimit.RateLimitProperties;
import com.docpilot.api.ratelimit.RateLimiter;
import com.docpilot.api.security.AuthExceptions.EmailAlreadyRegisteredException;
import com.docpilot.api.security.AuthExceptions.InvalidRefreshTokenException;
import com.docpilot.api.security.AuthExceptions.RegistrationDisabledException;
import com.docpilot.api.security.DocPilotUserDetailsService.DocPilotUserDetails;
import com.docpilot.domain.NotFoundException;
import com.docpilot.domain.RefreshTokenRevocation;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.persistence.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * Registration, login, refresh and logout (ADR-0003, ADR-0009). Login and refresh return a short-lived access token
 * plus a rotated refresh token; the controller puts the refresh token into an HttpOnly cookie.
 */
@Slf4j
@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokenService accessTokenService;
    private final RefreshTokenService refreshTokenService;
    private final RateLimiter rateLimiter;
    private final RateLimitProperties rateLimitProperties;
    private final DocPilotSecurityProperties securityProperties;
    private final MeterRegistry meterRegistry;
    private final TransactionTemplate transactionTemplate;

    public AuthService(AuthenticationManager authenticationManager, UserRepository userRepository,
                       PasswordEncoder passwordEncoder, AccessTokenService accessTokenService,
                       RefreshTokenService refreshTokenService, RateLimiter rateLimiter,
                       RateLimitProperties rateLimitProperties, DocPilotSecurityProperties securityProperties,
                       MeterRegistry meterRegistry, PlatformTransactionManager transactionManager) {
        this.authenticationManager = authenticationManager;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.accessTokenService = accessTokenService;
        this.refreshTokenService = refreshTokenService;
        this.rateLimiter = rateLimiter;
        this.rateLimitProperties = rateLimitProperties;
        this.securityProperties = securityProperties;
        this.meterRegistry = meterRegistry;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /** Creates a USER account. Admins are only created by the bootstrap configuration. */
    public User register(String email, String password, String displayName) {
        if (!securityProperties.registrationEnabled()) {
            throw new RegistrationDisabledException();
        }
        String normalizedEmail = User.normalizeEmail(email);
        PasswordPolicy.validate(password);
        String hash = passwordEncoder.encode(password);
        try {
            User user = transactionTemplate.execute(status -> {
                if (userRepository.existsByEmail(normalizedEmail)) {
                    throw new EmailAlreadyRegisteredException();
                }
                return userRepository.saveAndFlush(User.register(normalizedEmail, hash, displayName, UserRole.USER));
            });
            meterRegistry.counter("docpilot.auth.registrations").increment();
            log.info("Registered user [{}]", user.getId());
            return user;
        } catch (DataIntegrityViolationException e) {
            // Two concurrent registrations with the same email: the unique constraint decides
            throw new EmailAlreadyRegisteredException();
        }
    }

    /**
     * Checks the password and starts a new login session.
     *
     * @throws AuthenticationException (401) for a wrong password, unknown or disabled account
     * @throws RateLimitExceededException (429) after too many attempts for this account
     */
    public AuthResult login(String email, String password) {
        String limitKey = "login:" + normalizeForLimit(email);
        RateLimitProperties.Rule rule = rateLimitProperties.getLogin();
        if (rateLimitProperties.isEnabled()) {
            RateLimiter.RateLimitDecision decision = rateLimiter.tryAcquire(limitKey, rule.getLimit(), rule.getWindow());
            if (!decision.allowed()) {
                meterRegistry.counter("docpilot.ratelimit.rejected", "rule", "login").increment();
                throw new RateLimitExceededException(decision.retryAfterSeconds());
            }
        }

        Authentication authentication;
        try {
            authentication = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(email, password));
        } catch (AuthenticationException e) {
            meterRegistry.counter("docpilot.auth.logins", "outcome", "failure").increment();
            throw e;
        }
        UUID userId = ((DocPilotUserDetails) authentication.getPrincipal()).id();

        AuthResult result = transactionTemplate.execute(status -> {
            User user = userRepository.findById(userId).orElseThrow(() -> new NotFoundException("User", userId));
            user.recordLogin(Instant.now());
            RefreshTokenService.IssuedRefreshToken refreshToken = refreshTokenService.startSession(userId);
            return new AuthResult(user, accessTokenService.issue(user), refreshToken);
        });
        meterRegistry.counter("docpilot.auth.logins", "outcome", "success").increment();
        log.info("User [{}] logged in", userId);
        return result;
    }

    /**
     * Exchanges a refresh token for a new access token and a new refresh token.
     *
     * @throws InvalidRefreshTokenException (401) for a missing, unknown, expired, revoked or reused token, or a
     *                                      disabled account
     */
    public AuthResult refresh(String rawRefreshToken) {
        RefreshOutcome outcome = transactionTemplate.execute(status -> {
            RefreshTokenService.Rotation rotation = refreshTokenService.rotate(rawRefreshToken);
            if (rotation.isRejected()) {
                return new RefreshOutcome(null, rotation.rejection().name().toLowerCase());
            }
            User user = userRepository.findById(rotation.userId()).orElse(null);
            if (user == null || !user.isEnabled()) {
                refreshTokenService.revokeAllForUser(rotation.userId(), RefreshTokenRevocation.USER_DISABLED);
                return new RefreshOutcome(null, "account_disabled");
            }
            return new RefreshOutcome(new AuthResult(user, accessTokenService.issue(user), rotation.token()), null);
        });
        if (outcome.result() == null) {
            meterRegistry.counter("docpilot.auth.refreshes", "outcome", outcome.rejection()).increment();
            throw new InvalidRefreshTokenException(outcome.rejection());
        }
        meterRegistry.counter("docpilot.auth.refreshes", "outcome", "success").increment();
        return outcome.result();
    }

    /** Ends the login session of this refresh token (all its rotations). Missing or unknown tokens are ignored. */
    public void logout(String rawRefreshToken) {
        transactionTemplate.executeWithoutResult(status -> refreshTokenService.revokeSession(rawRefreshToken));
    }

    public User currentUser(UUID userId) {
        return userRepository.findById(userId).orElseThrow(() -> new NotFoundException("User", userId));
    }

    private static String normalizeForLimit(String email) {
        try {
            return User.normalizeEmail(email);
        } catch (IllegalArgumentException e) {
            return "invalid";
        }
    }

    public record AuthResult(User user, AccessTokenService.IssuedAccessToken accessToken,
                             RefreshTokenService.IssuedRefreshToken refreshToken) {
    }

    private record RefreshOutcome(AuthResult result, String rejection) {
    }
}
