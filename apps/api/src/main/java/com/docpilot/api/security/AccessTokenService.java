package com.docpilot.api.security;

import com.docpilot.domain.User;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Issues short-lived access tokens (default 15 minutes). Claims: {@code sub} = user id, {@code email},
 * {@code roles}, {@code iss}, {@code aud}, {@code iat}, {@code exp}, {@code jti}. No password data, no PII beyond
 * the email. A disabled account keeps a valid access token until it expires; refresh is refused immediately.
 */
@Service
public class AccessTokenService {

    private final JwtEncoder jwtEncoder;
    private final DocPilotSecurityProperties.Jwt properties;

    public AccessTokenService(JwtEncoder jwtEncoder, DocPilotSecurityProperties securityProperties) {
        this.jwtEncoder = jwtEncoder;
        this.properties = securityProperties.jwt();
    }

    public IssuedAccessToken issue(User user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.accessTokenTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .audience(List.of(properties.audience()))
                .subject(user.getId().toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(JwtConfiguration.EMAIL_CLAIM, user.getEmail())
                .claim(JwtConfiguration.ROLES_CLAIM, user.getRole().grantedRoles())
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).type("JWT").build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedAccessToken(token, expiresAt);
    }

    public record IssuedAccessToken(String value, Instant expiresAt) {
        @Override
        public String toString() {
            return "IssuedAccessToken[expiresAt=" + expiresAt + "]";
        }
    }
}
