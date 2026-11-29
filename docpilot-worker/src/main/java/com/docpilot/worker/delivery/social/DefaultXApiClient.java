package com.docpilot.worker.delivery.social;

import com.docpilot.common.observability.DocPilotTracer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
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

    private final ObjectProvider<DocPilotTracer> tracerProvider;
    private final String apiUrl;

    public DefaultXApiClient(ObjectProvider<DocPilotTracer> tracerProvider,
                             @Value("${docpilot.delivery.x.api-url:https://api.twitter.com/2/tweets}") String apiUrl) {
        this.tracerProvider = tracerProvider;
        this.apiUrl = apiUrl;
    }

    @Override
    public String postTweet(String content) {
        DocPilotTracer tracer = tracerProvider.getIfAvailable();
        if (tracer == null) {
            return post(content);
        }
        try {
            return tracer.recordExternalCall("x_api", "post_tweet", () -> post(content));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("X API call failed: " + e.getMessage(), e);
        }
    }

    private String post(String content) {
        String tweetId = "tweet-" + UUID.randomUUID();
        log.info("[SIMULATED] Posting to X API [endpoint={}] (generated tweetId={}): {}", apiUrl, tweetId, content);
        return tweetId;
    }
}
