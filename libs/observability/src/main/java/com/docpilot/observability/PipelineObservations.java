package com.docpilot.observability;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Pipeline stages and external calls as Micrometer {@link Observation}s (finding F-17). One observation gives a
 * timer (Prometheus) and a span (OpenTelemetry → Jaeger) at the same time; the span joins whatever trace is current
 * (an HTTP request, a Kafka record). Metric names are kept from the hand-written tracer so dashboards keep working:
 * {@value #STAGE} (tag {@code stage}) and {@value #EXTERNAL_CALL} (tags {@code client}, {@code operation});
 * failures are tagged {@code error=<ExceptionClass>} by Micrometer.
 * AI, vector store, HTTP and Kafka calls are instrumented by Spring AI, Spring MVC and Spring Kafka themselves.
 */
@Component
public class PipelineObservations {

    public static final String STAGE = "docpilot.stage.duration";
    public static final String EXTERNAL_CALL = "docpilot.external.call.duration";

    private final ObservationRegistry registry;

    @Autowired
    public PipelineObservations(ObjectProvider<ObservationRegistry> registry) {
        this(registry.getIfAvailable(() -> ObservationRegistry.NOOP));
    }

    public PipelineObservations(ObservationRegistry registry) {
        this.registry = registry;
    }

    public static PipelineObservations noop() {
        return new PipelineObservations(ObservationRegistry.NOOP);
    }

    public <T> T stage(String stage, UUID documentId, Supplier<T> work) {
        return stageObservation(stage, documentId).observe(work);
    }

    public void stage(String stage, UUID documentId, Runnable work) {
        stageObservation(stage, documentId).observe(work);
    }

    public <T> T externalCall(String client, String operation, Supplier<T> work) {
        return Observation.createNotStarted(EXTERNAL_CALL, registry)
                .contextualName(client + " " + operation)
                .lowCardinalityKeyValue("client", client)
                .lowCardinalityKeyValue("operation", operation)
                .observe(work);
    }

    private Observation stageObservation(String stage, UUID documentId) {
        Observation observation = Observation.createNotStarted(STAGE, registry)
                .contextualName("stage " + stage)
                .lowCardinalityKeyValue("stage", stage);
        if (documentId != null) {
            observation.highCardinalityKeyValue("document.id", documentId.toString());
        }
        String correlationId = CorrelationContext.getCorrelationId();
        if (correlationId != null) {
            observation.highCardinalityKeyValue("correlation.id", correlationId);
        }
        return observation;
    }
}
