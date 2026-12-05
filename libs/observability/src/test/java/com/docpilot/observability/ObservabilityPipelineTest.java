package com.docpilot.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ObservabilityPipelineTest {

    private MeterRegistry meterRegistry;
    private PipelineObservations observations;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meterRegistry));
        observations = new PipelineObservations(registry);
        CorrelationContext.clear();
    }

    @Test
    @DisplayName("CorrelationContext sets, scopes and clears the correlationId in MDC")
    void shouldManageCorrelationIdInMdc() {
        CorrelationContext.setCorrelationId("outer");
        try (var ignored = CorrelationContext.open("inner")) {
            assertThat(MDC.get(CorrelationContext.CORRELATION_ID_MDC_KEY)).isEqualTo("inner");
        }
        assertThat(CorrelationContext.getCorrelationId()).isEqualTo("outer");

        CorrelationContext.clear();
        assertThat(CorrelationContext.getCorrelationId()).isNull();
        String generated = CorrelationContext.getOrGenerateCorrelationId(null);
        assertThat(generated).isNotBlank().isEqualTo(CorrelationContext.getCorrelationId());
    }

    @Test
    @DisplayName("A stage observation records docpilot.stage.duration tagged with the stage (dashboard metric name)")
    void stageRecordsTimer() {
        String result = observations.stage("analysis", UUID.randomUUID(), () -> "done");

        assertThat(result).isEqualTo("done");
        Timer timer = meterRegistry.find(PipelineObservations.STAGE).tag("stage", "analysis").tag("error", "none").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("A failing external call is rethrown and tagged with the exception type")
    void externalCallFailureIsTagged() {
        assertThatThrownBy(() -> observations.externalCall("smtp", "send_email", () -> {
            throw new IllegalStateException("SMTP down");
        })).isInstanceOf(IllegalStateException.class);

        Timer timer = meterRegistry.find(PipelineObservations.EXTERNAL_CALL)
                .tag("client", "smtp").tag("operation", "send_email").tag("error", "IllegalStateException").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("The no-op variant just runs the work (unit tests without a registry)")
    void noopRunsWork() {
        assertThat(PipelineObservations.noop().stage("upload", null, () -> 42)).isEqualTo(42);
    }

    @Test
    @DisplayName("DocPilotMetrics tracks retries, DLQ counts and consumer lag")
    void shouldTrackCountersAndLag() {
        DocPilotMetrics metrics = new DocPilotMetrics(meterRegistry);
        metrics.recordRetry("kafka_consumer", "document.uploaded");
        metrics.recordDlqMessage("document.uploaded", "document.uploaded.dlq");
        metrics.updateConsumerLag("group", "document.uploaded", 7);

        assertThat(meterRegistry.get(DocPilotMetrics.METRIC_RETRIES_TOTAL).counter().count()).isEqualTo(1);
        assertThat(meterRegistry.get(DocPilotMetrics.METRIC_DLQ_MESSAGES_TOTAL).counter().count()).isEqualTo(1);
        assertThat(meterRegistry.get(DocPilotMetrics.METRIC_KAFKA_CONSUMER_LAG).gauge().value()).isEqualTo(7);
    }

    @Test
    @DisplayName("Scheduled-task runs are not observed (no root trace per relay poll); pipeline observations are")
    void scheduledRunsAreIgnored() {
        var predicate = new ObservabilityConfiguration().ignoreScheduledTaskRuns();
        assertThat(predicate.test(ObservabilityConfiguration.SCHEDULED_TASK_OBSERVATION, new io.micrometer.observation.Observation.Context())).isFalse();
        assertThat(predicate.test(PipelineObservations.STAGE, new io.micrometer.observation.Observation.Context())).isTrue();
    }
}
