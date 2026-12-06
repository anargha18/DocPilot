package com.docpilot.worker.delivery.social;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code docpilot.delivery.x.*} (finding F-20, ADR-0011). {@code mode=simulator} (default) posts nothing and labels
 * the result as simulated; {@code mode=api} posts through the X API v2 with OAuth 1.0a user-context credentials
 * (an app's API key/secret plus the posting account's access token/secret, which do not expire).
 */
@ConfigurationProperties(prefix = "docpilot.delivery.x")
public class XDeliveryProperties {

    public enum Mode { SIMULATOR, API }

    private Mode mode = Mode.SIMULATOR;
    private String baseUrl = "https://api.x.com";
    private String apiKey = "";
    private String apiSecret = "";
    private String accessToken = "";
    private String accessTokenSecret = "";
    /** Both below the social time limiter (5 s), so the client's own timeout fires first. */
    private Duration connectTimeout = Duration.ofSeconds(2);
    private Duration readTimeout = Duration.ofSeconds(3);

    public Mode getMode() { return mode; }
    public void setMode(Mode mode) { this.mode = mode; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getApiSecret() { return apiSecret; }
    public void setApiSecret(String apiSecret) { this.apiSecret = apiSecret; }
    public String getAccessToken() { return accessToken; }
    public void setAccessToken(String accessToken) { this.accessToken = accessToken; }
    public String getAccessTokenSecret() { return accessTokenSecret; }
    public void setAccessTokenSecret(String accessTokenSecret) { this.accessTokenSecret = accessTokenSecret; }
    public Duration getConnectTimeout() { return connectTimeout; }
    public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
    public Duration getReadTimeout() { return readTimeout; }
    public void setReadTimeout(Duration readTimeout) { this.readTimeout = readTimeout; }
}
