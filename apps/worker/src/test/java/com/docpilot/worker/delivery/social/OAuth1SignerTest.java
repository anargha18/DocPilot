package com.docpilot.worker.delivery.social;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

class OAuth1SignerTest {

    /** The worked example from X's "Creating a signature" documentation (OAuth 1.0a, HMAC-SHA1). */
    @Test
    void matchesThePublishedExampleSignature() {
        OAuth1Signer signer = new OAuth1Signer("xvz1evFS4wEEPTGEFPHBog", "kAcSOqF21Fu85e7zjz7ZN2U4ZRhfV3WpwPAoE3Z7kBw",
                "370773112-GmHxMAgYyLbNEtIKZeRNFsMKPR9EyMZeS9weJAEb", "LswwdoUaIvS8ltyTt5jkRh4J50vUPVVHtR2YPi5kE",
                Clock.systemUTC());
        Map<String, String> oauth = new TreeMap<>(Map.of(
                "oauth_consumer_key", "xvz1evFS4wEEPTGEFPHBog",
                "oauth_nonce", "kYjzVBB8Y0ZFabxSWbWovY3uYSQ2pTgmZeNu2VS4cg",
                "oauth_signature_method", "HMAC-SHA1",
                "oauth_timestamp", "1318622958",
                "oauth_token", "370773112-GmHxMAgYyLbNEtIKZeRNFsMKPR9EyMZeS9weJAEb",
                "oauth_version", "1.0"));

        String signature = signer.signature("POST", "https://api.twitter.com/1.1/statuses/update.json",
                Map.of("status", "Hello Ladies + Gentlemen, a signed OAuth request!", "include_entities", "true"), oauth);

        assertThat(signature).isEqualTo("hCtSmYh+iHYCEqBWrE7C7hYmtUk=");
    }

    @Test
    void headerCarriesAllOauthParametersPercentEncoded() {
        OAuth1Signer signer = new OAuth1Signer("key", "secret", "token", "token-secret", Clock.systemUTC());
        String header = signer.authorization("POST", "https://api.x.com/2/tweets", Map.of(), "abc", 1_700_000_000L);

        assertThat(header).startsWith("OAuth ")
                .contains("oauth_consumer_key=\"key\"", "oauth_nonce=\"abc\"", "oauth_signature_method=\"HMAC-SHA1\"",
                        "oauth_timestamp=\"1700000000\"", "oauth_token=\"token\"", "oauth_version=\"1.0\"",
                        "oauth_signature=\"");
        assertThat(header).doesNotContain("token-secret", "\"secret\"");
    }

    @Test
    void encodingFollowsRfc3986() {
        assertThat(OAuth1Signer.encode("Ladies + Gentlemen*~")).isEqualTo("Ladies%20%2B%20Gentlemen%2A~");
    }
}
