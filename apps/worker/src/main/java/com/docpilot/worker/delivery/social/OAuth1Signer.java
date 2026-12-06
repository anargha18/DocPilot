package com.docpilot.worker.delivery.social;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * OAuth 1.0a request signing, HMAC-SHA1 (RFC 5849), as the X API requires for user-context requests. A JSON body
 * is not part of the signature; only query/form parameters and the {@code oauth_*} parameters are.
 */
public class OAuth1Signer {

    private final String consumerKey;
    private final String consumerSecret;
    private final String token;
    private final String tokenSecret;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    public OAuth1Signer(String consumerKey, String consumerSecret, String token, String tokenSecret, Clock clock) {
        this.consumerKey = consumerKey;
        this.consumerSecret = consumerSecret;
        this.token = token;
        this.tokenSecret = tokenSecret;
        this.clock = clock;
    }

    /** The {@code Authorization} header value for a request. */
    public String authorization(String method, String baseUrl, Map<String, String> requestParameters) {
        byte[] nonce = new byte[16];
        random.nextBytes(nonce);
        return authorization(method, baseUrl, requestParameters, HexFormat.of().formatHex(nonce),
                clock.instant().getEpochSecond());
    }

    String authorization(String method, String baseUrl, Map<String, String> requestParameters, String nonce,
                         long timestamp) {
        Map<String, String> oauth = new TreeMap<>();
        oauth.put("oauth_consumer_key", consumerKey);
        oauth.put("oauth_nonce", nonce);
        oauth.put("oauth_signature_method", "HMAC-SHA1");
        oauth.put("oauth_timestamp", Long.toString(timestamp));
        oauth.put("oauth_token", token);
        oauth.put("oauth_version", "1.0");
        oauth.put("oauth_signature", signature(method, baseUrl, requestParameters, oauth));
        return "OAuth " + oauth.entrySet().stream()
                .map(e -> encode(e.getKey()) + "=\"" + encode(e.getValue()) + "\"")
                .collect(Collectors.joining(", "));
    }

    String signature(String method, String baseUrl, Map<String, String> requestParameters, Map<String, String> oauth) {
        TreeMap<String, String> encoded = new TreeMap<>();
        requestParameters.forEach((k, v) -> encoded.put(encode(k), encode(v)));
        oauth.forEach((k, v) -> encoded.put(encode(k), encode(v)));
        String parameterString = encoded.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
        String base = method.toUpperCase() + "&" + encode(baseUrl) + "&" + encode(parameterString);
        String key = encode(consumerSecret) + "&" + encode(tokenSecret);
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(base.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 unavailable", e);
        }
    }

    /** RFC 3986 percent-encoding (unreserved characters stay). */
    static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8)
                .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }
}
