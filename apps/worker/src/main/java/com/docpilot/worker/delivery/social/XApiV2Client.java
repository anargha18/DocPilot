package com.docpilot.worker.delivery.social;

import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.delivery.DeliveryReceipt;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.http.HttpClient;
import java.time.Clock;
import java.util.Map;

/**
 * Real X client ({@code docpilot.delivery.x.mode=api}): {@code POST /2/tweets} with OAuth 1.0a user context.
 * One attempt per call: a failure marks the communication FAILED and the Kafka error handler retries the record.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "docpilot.delivery.x.mode", havingValue = "api")
public class XApiV2Client implements XApiClient {

    static final String TWEETS_PATH = "/2/tweets";

    record CreateTweet(String text) {
    }

    record TweetResponse(Data data) {
        record Data(String id, String text) {
        }
    }

    private final RestClient restClient;
    private final OAuth1Signer signer;
    private final String tweetsUrl;
    private final PipelineObservations observations;

    public XApiV2Client(XDeliveryProperties properties, PipelineObservations observations) {
        this(properties, observations, RestClient.builder().requestFactory(requestFactory(properties)), Clock.systemUTC());
    }

    XApiV2Client(XDeliveryProperties properties, PipelineObservations observations, RestClient.Builder builder,
                 Clock clock) {
        requireCredentials(properties);
        this.restClient = builder.build();
        this.signer = new OAuth1Signer(properties.getApiKey(), properties.getApiSecret(), properties.getAccessToken(),
                properties.getAccessTokenSecret(), clock);
        this.tweetsUrl = properties.getBaseUrl().replaceAll("/+$", "") + TWEETS_PATH;
        this.observations = observations;
        log.info("X client: posting to {} (OAuth 1.0a user context)", tweetsUrl);
    }

    @Override
    public DeliveryReceipt postTweet(String content) {
        return observations.externalCall("x_api", "post_tweet", () -> post(content));
    }

    private DeliveryReceipt post(String content) {
        try {
            TweetResponse response = restClient.post()
                    .uri(tweetsUrl)
                    .header("Authorization", signer.authorization("POST", tweetsUrl, Map.of()))
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(new CreateTweet(content))
                    .retrieve()
                    .body(TweetResponse.class);
            if (response == null || response.data() == null || response.data().id() == null) {
                throw new IllegalStateException("X API returned no post id");
            }
            log.info("Posted to X (id={})", response.data().id());
            return DeliveryReceipt.real(response.data().id());
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            throw new IllegalStateException("X API returned " + e.getStatusCode().value() + ": "
                    + (body.length() > 300 ? body.substring(0, 300) : body), e);
        }
    }

    private static JdkClientHttpRequestFactory requestFactory(XDeliveryProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(properties.getConnectTimeout()).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(properties.getReadTimeout());
        return factory;
    }

    private static void requireCredentials(XDeliveryProperties p) {
        if (isBlank(p.getApiKey()) || isBlank(p.getApiSecret()) || isBlank(p.getAccessToken())
                || isBlank(p.getAccessTokenSecret())) {
            throw new IllegalStateException("docpilot.delivery.x.mode=api needs X_API_KEY, X_API_SECRET, "
                    + "X_ACCESS_TOKEN and X_ACCESS_TOKEN_SECRET");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
