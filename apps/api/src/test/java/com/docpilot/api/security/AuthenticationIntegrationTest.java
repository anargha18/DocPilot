package com.docpilot.api.security;

import com.docpilot.domain.RefreshToken;
import com.docpilot.domain.RefreshTokenRevocation;
import com.docpilot.domain.User;
import com.docpilot.domain.UserRole;
import com.docpilot.messaging.dlq.DlqManagementService;
import com.docpilot.persistence.RefreshTokenRepository;
import com.docpilot.persistence.UserRepository;
import com.docpilot.persistence.testsupport.PostgresTestDatabase;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockCookie;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F-11 / ADR-0009: accounts, access tokens, rotating refresh tokens, roles, CORS and error responses. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(PostgresTestDatabase.class)
class AuthenticationIntegrationTest {

    private static final String PASSWORD = "correct horse battery staple";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JwtDecoder jwtDecoder;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private DlqManagementService dlqManagementService;

    // ------------------------------------------------------------------ unauthenticated access

    @Test
    @DisplayName("Requests without a token get 401 JSON with WWW-Authenticate: Bearer; health stays public")
    void unauthenticatedRequestsAreRejected() throws Exception {
        for (String path : List.of("/api/v1/documents", "/api/v1/ping", "/api/v1/auth/me",
                "/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")) {
            mockMvc.perform(get(path))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                    .andExpect(jsonPath("$.status").value(401))
                    .andExpect(jsonPath("$.error").value("Unauthorized"));
        }
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/some/unknown/path")).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ registration

    @Test
    @DisplayName("Register creates a USER with a BCrypt hash; duplicate emails (any case) get 409, weak passwords 400")
    void registration() throws Exception {
        String email = unique("New.User");
        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json("email", email, "password", PASSWORD, "displayName", "New User")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value(email.toLowerCase()))
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist())
                .andExpect(content -> assertThat(content.getResponse().getContentAsString()).doesNotContain(PASSWORD));

        User stored = userRepository.findByEmail(email.toLowerCase()).orElseThrow();
        assertThat(stored.getPasswordHash()).startsWith("{bcrypt}$2");
        assertThat(passwordEncoder.matches(PASSWORD, stored.getPasswordHash())).isTrue();

        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json("email", email.toUpperCase(), "password", PASSWORD)))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json("email", unique("weak"), "password", "short")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("at least 12 characters")));
        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json("email", "not-an-email", "password", PASSWORD)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(json("email", unique("long"), "password", "x".repeat(73))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("72 bytes")));
    }

    // ------------------------------------------------------------------ login + access token

    @Test
    @DisplayName("Login returns a 15-minute access token with sub/email/roles/iss/aud and an HttpOnly SameSite=Strict refresh cookie")
    void loginIssuesTokens() throws Exception {
        User user = registered(unique("login"), UserRole.USER);

        MvcResult result = login(user.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.id").value(user.getId().toString()))
                .andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andReturn();

        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(body.get("expiresIn").asLong()).isBetween(890L, 900L);
        Jwt jwt = jwtDecoder.decode(body.get("accessToken").asText());
        assertThat(jwt.getSubject()).isEqualTo(user.getId().toString());
        assertThat(jwt.getClaimAsString("email")).isEqualTo(user.getEmail());
        assertThat(jwt.getClaimAsStringList("roles")).containsExactly("USER");
        assertThat(jwt.getAudience()).containsExactly("docpilot");
        assertThat(jwt.getClaimAsString("iss")).isEqualTo("docpilot-api");
        assertThat(jwt.getId()).isNotBlank();
        assertThat(Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt())).isEqualTo(Duration.ofMinutes(15));

        MockCookie cookie = (MockCookie) result.getResponse().getCookie("docpilot_refresh");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSameSite()).isEqualTo("Strict");
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.getMaxAge()).isBetween((int) Duration.ofDays(7).minusMinutes(1).toSeconds(),
                (int) Duration.ofDays(7).toSeconds());
        // Only the hash is stored
        assertThat(refreshTokenRepository.findAll()).noneMatch(t -> t.getTokenHash().equals(cookie.getValue()))
                .anyMatch(t -> t.getTokenHash().equals(RefreshTokenService.hash(cookie.getValue())));
        assertThat(userRepository.findById(user.getId()).orElseThrow().getLastLoginAt()).isNotNull();

        String token = body.get("accessToken").asText();
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.getEmail()))
                .andExpect(jsonPath("$.roles[0]").value("USER"));
        mockMvc.perform(get("/api/v1/documents").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Wrong password, unknown email and disabled account all get the same 401 message")
    void loginFailuresLookAlike() throws Exception {
        User user = registered(unique("fail"), UserRole.USER);
        User disabled = registered(unique("disabled"), UserRole.USER);
        disabled.disable();
        userRepository.save(disabled);

        for (String[] credentials : List.of(new String[]{user.getEmail(), "wrong password here"},
                new String[]{unique("nobody"), PASSWORD}, new String[]{disabled.getEmail(), PASSWORD})) {
            login(credentials[0], credentials[1])
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("Invalid email or password"))
                    .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        }
    }

    @Test
    @DisplayName("Expired, foreign-issuer, wrong-audience, wrongly signed and unsigned tokens are rejected with 401")
    void invalidAccessTokensAreRejected() throws Exception {
        User user = registered(unique("tokens"), UserRole.USER);
        Instant now = Instant.now();

        String expired = token(user, "docpilot-api", "docpilot", now.minusSeconds(3600), now.minusSeconds(120), jwtEncoder);
        String foreignIssuer = token(user, "someone-else", "docpilot", now, now.plusSeconds(600), jwtEncoder);
        String wrongAudience = token(user, "docpilot-api", "other-app", now, now.plusSeconds(600), jwtEncoder);
        JwtEncoder otherKey = NimbusJwtEncoder.withSecretKey(new SecretKeySpec(
                "another-secret-that-is-at-least-32-bytes!".getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256).build();
        String wrongSignature = token(user, "docpilot-api", "docpilot", now, now.plusSeconds(600), otherKey);
        String unsigned = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + user.getId() + "\",\"roles\":[\"ADMIN\"]}").getBytes(StandardCharsets.UTF_8)) + ".";

        for (String bad : List.of(expired, foreignIssuer, wrongAudience, wrongSignature, unsigned, "garbage")) {
            mockMvc.perform(get("/api/v1/documents").header(HttpHeaders.AUTHORIZATION, "Bearer " + bad))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.message").value("A valid access token is required"));
        }
        String valid = token(user, "docpilot-api", "docpilot", now, now.plusSeconds(600), jwtEncoder);
        mockMvc.perform(get("/api/v1/documents").header(HttpHeaders.AUTHORIZATION, "Bearer " + valid))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ refresh rotation

    @Test
    @DisplayName("Refresh rotates the token; reusing the old one revokes the whole session (theft detection)")
    void refreshRotationAndReuseDetection() throws Exception {
        User user = registered(unique("refresh"), UserRole.USER);
        Cookie first = login(user.getEmail(), PASSWORD).andReturn().getResponse().getCookie("docpilot_refresh");

        MvcResult refreshed = mockMvc.perform(post("/api/v1/auth/refresh").cookie(first))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.email").value(user.getEmail()))
                .andReturn();
        Cookie second = refreshed.getResponse().getCookie("docpilot_refresh");
        assertThat(second.getValue()).isNotEqualTo(first.getValue());

        // The old token was rotated: presenting it again is reuse -> 401, cookie cleared, family revoked
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(first))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(second))
                .andExpect(status().isUnauthorized());

        RefreshToken rotated = refreshTokenRepository.findAll().stream()
                .filter(t -> t.getTokenHash().equals(RefreshTokenService.hash(first.getValue()))).findFirst().orElseThrow();
        assertThat(refreshTokenRepository.findByFamilyIdOrderByIssuedAtAsc(rotated.getFamilyId()))
                .extracting(RefreshToken::getRevokedReason)
                .containsExactly(RefreshTokenRevocation.ROTATED, RefreshTokenRevocation.REUSE_DETECTED);
    }

    @Test
    @DisplayName("Logout revokes the session and clears the cookie; refresh without a cookie gets 401")
    void logoutAndMissingCookie() throws Exception {
        User user = registered(unique("logout"), UserRole.USER);
        Cookie cookie = login(user.getEmail(), PASSWORD).andReturn().getResponse().getCookie("docpilot_refresh");

        mockMvc.perform(post("/api/v1/auth/logout").cookie(cookie))
                .andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("docpilot_refresh=;")))
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));
        mockMvc.perform(post("/api/v1/auth/refresh").cookie(cookie)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/refresh")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/logout")).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("A disabled account cannot refresh; its sessions are revoked")
    void disabledAccountCannotRefresh() throws Exception {
        User user = registered(unique("disable-later"), UserRole.USER);
        Cookie cookie = login(user.getEmail(), PASSWORD).andReturn().getResponse().getCookie("docpilot_refresh");
        User stored = userRepository.findById(user.getId()).orElseThrow();
        stored.disable();
        userRepository.save(stored);

        mockMvc.perform(post("/api/v1/auth/refresh").cookie(cookie)).andExpect(status().isUnauthorized());
        assertThat(refreshTokenRepository.findAll()).filteredOn(t -> t.getUserId().equals(user.getId()))
                .allMatch(RefreshToken::isRevoked);
    }

    // ------------------------------------------------------------------ roles, CORS, errors

    @Test
    @DisplayName("USER gets 403 on admin endpoints and actuator metrics; ADMIN gets 200")
    void roleSeparation() throws Exception {
        when(dlqManagementService.inspectDlq(anyString(), anyInt())).thenReturn(List.of());
        String userToken = accessToken(registered(unique("plain"), UserRole.USER));
        String adminToken = accessToken(registered(unique("admin"), UserRole.ADMIN));

        mockMvc.perform(get("/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("CORS: configured origin may call with credentials; other origins are refused")
    void cors() throws Exception {
        mockMvc.perform(options("/api/v1/documents")
                        .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173"))
                .andExpect(header().string(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true"));

        mockMvc.perform(options("/api/v1/documents")
                        .header(HttpHeaders.ORIGIN, "https://evil.example")
                        .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN));
    }

    @Test
    @DisplayName("Errors never leak internals: unexpected exceptions give a generic 500; bad ids 400; unknown routes 404")
    void errorResponses() throws Exception {
        String adminToken = accessToken(registered(unique("errors"), UserRole.ADMIN));
        when(dlqManagementService.inspectDlq(anyString(), anyInt()))
                .thenThrow(new IllegalStateException("FATAL: password authentication failed for user docpilot"));

        mockMvc.perform(get("/api/v1/admin/dlq/messages?topic=document.uploaded.dlq")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"))
                .andExpect(content -> assertThat(content.getResponse().getContentAsString())
                        .doesNotContain("password").doesNotContain("docpilot"));

        mockMvc.perform(get("/api/v1/documents/not-a-uuid").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(not(containsString("UUID string"))));
        mockMvc.perform(get("/api/v1/no-such-route").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
        mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Malformed request body"));
    }

    // ------------------------------------------------------------------ helpers

    private User registered(String email, UserRole role) {
        return userRepository.save(User.register(email, passwordEncoder.encode(PASSWORD), null, role));
    }

    private String accessToken(User user) throws Exception {
        MvcResult result = login(user.getEmail(), PASSWORD).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private ResultActions login(String email, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json("email", email, "password", password)));
    }

    private static String token(User user, String issuer, String audience, Instant issuedAt, Instant expiresAt,
                                JwtEncoder encoder) {
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(issuer).audience(List.of(audience))
                .subject(user.getId().toString()).issuedAt(issuedAt).expiresAt(expiresAt)
                .claim("email", user.getEmail()).claim("roles", List.of("USER")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private String json(String... keyValues) throws Exception {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], keyValues[i + 1]);
        }
        return objectMapper.writeValueAsString(map);
    }

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@docpilot.test";
    }
}
