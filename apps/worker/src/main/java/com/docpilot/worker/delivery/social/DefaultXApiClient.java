package com.docpilot.worker.delivery.social;

import com.docpilot.observability.PipelineObservations;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Placeholder X (Twitter) client: logs the post and returns a generated id (finding F-20, Phase 7 decides between a
 * real integration and a clearly labelled simulator). One attempt per call; no internal retry (finding F-09).
 */
@Slf4j
@Component
public class DefaultXApiClient implements XApiClient {

    private final PipelineObservations observations;
    private final String apiUrl;

    public DefaultXApiClient(PipelineObservations observations,
                             @Value("${docpilot.delivery.x.api-url:https://api.twitter.com/2/tweets}") String apiUrl) {
        this.observations = observations;
        this.apiUrl = apiUrl;
    }

    @Override
    public String postTweet(String content) {
        return observations.externalCall("x_api", "post_tweet", () -> post(content));
    }

    private String post(String content) {
        String tweetId = "tweet-" + UUID.randomUUID();
        log.info("[SIMULATED] Posting to X API [endpoint={}] (generated tweetId={}): {}", apiUrl, tweetId, content);
        return tweetId;
    }
}
