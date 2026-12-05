package com.docpilot.observability;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Bridges the current trace across the transactional outbox. The outbox row is published later by another thread,
 * so the writer stores the W3C {@code traceparent} of the current span ({@link #currentTraceParent}) and the relay
 * re-opens it as the parent of the publish span ({@link #continueTrace}). Spring Kafka's observation then injects
 * the header into the record and the consumer's span joins the same trace. Without a tracer (plain unit tests)
 * everything degrades to no-ops.
 */
@Component
public class TraceContext {

    public static final String TRACEPARENT = "traceparent";

    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    public TraceContext(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** @return the W3C traceparent of the current span, or null if there is none */
    public String currentTraceParent() {
        Tracer t = tracer.getIfAvailable();
        Propagator p = propagator.getIfAvailable();
        if (t == null || p == null) {
            return null;
        }
        Span span = t.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        p.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }

    /** True when spans are recorded, so Spring Kafka will inject the trace headers itself. */
    public boolean isTracing() {
        return tracer.getIfAvailable() != null && propagator.getIfAvailable() != null;
    }

    /**
     * Runs {@code work} inside a new span named {@code name} whose parent is {@code traceParent} (or a new trace).
     */
    public <T> T continueTrace(String traceParent, String name, Supplier<T> work) {
        Tracer t = tracer.getIfAvailable();
        Propagator p = propagator.getIfAvailable();
        if (t == null || p == null) {
            return work.get();
        }
        Span.Builder builder = traceParent != null
                ? p.extract(Map.of(TRACEPARENT, traceParent), Map::get)
                : t.spanBuilder();
        Span span = builder.name(name).start();
        try (Tracer.SpanInScope ignored = t.withSpan(span)) {
            return work.get();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
