package com.docpilot.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ObservabilityConfiguration {

    /** Spring Framework's observation name for {@code @Scheduled} executions. */
    static final String SCHEDULED_TASK_OBSERVATION = "tasks.scheduled.execution";

    /**
     * The outbox relay, purge jobs and lag monitor poll every second or so; observing each run would add a root
     * trace per poll and bury the real ones. Work they do for an event still gets spans: the relay continues the
     * event's stored trace ({@link TraceContext}).
     */
    @Bean
    ObservationPredicate ignoreScheduledTaskRuns() {
        return (name, context) -> !SCHEDULED_TASK_OBSERVATION.equals(name);
    }
}
