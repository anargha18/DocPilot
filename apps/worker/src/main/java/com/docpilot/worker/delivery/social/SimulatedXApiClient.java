package com.docpilot.worker.delivery.social;

import com.docpilot.observability.PipelineObservations;
import com.docpilot.worker.delivery.DeliveryReceipt;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * X simulator (default, {@code docpilot.delivery.x.mode=simulator}): posts nothing. The result is labelled
 * everywhere: id prefix {@code simulated-}, {@code [X SIMULATOR]} log lines, {@code delivery_simulated} on the
 * communication, {@code deliverySimulated} in the API, a "Simulated" badge in the web app (finding F-20).
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "docpilot.delivery.x.mode", havingValue = "simulator", matchIfMissing = true)
public class SimulatedXApiClient implements XApiClient {

    public static final String ID_PREFIX = "simulated-";

    private final PipelineObservations observations;

    public SimulatedXApiClient(PipelineObservations observations) {
        this.observations = observations;
        log.warn("[X SIMULATOR] Social posts are NOT published to X (docpilot.delivery.x.mode=simulator)");
    }

    @Override
    public DeliveryReceipt postTweet(String content) {
        return observations.externalCall("x_simulator", "post_tweet", () -> {
            String id = ID_PREFIX + UUID.randomUUID();
            log.info("[X SIMULATOR] Not posted to X (id={}, {} chars)", id, content.length());
            return DeliveryReceipt.simulated(id);
        });
    }
}
