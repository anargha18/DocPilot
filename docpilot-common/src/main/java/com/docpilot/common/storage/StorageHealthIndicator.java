package com.docpilot.common.storage;

import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.stereotype.Component;

/** Reports object storage reachability as the {@code storage} component of /actuator/health. */
@Component
@ConditionalOnEnabledHealthIndicator("storage")
public class StorageHealthIndicator extends AbstractHealthIndicator {

    private final StorageService storageService;
    private final StorageProperties properties;

    public StorageHealthIndicator(StorageService storageService, StorageProperties properties) {
        this.storageService = storageService;
        this.properties = properties;
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        builder.withDetail("bucket", properties.bucket());
        if (storageService.isAvailable()) {
            builder.up();
        } else {
            builder.down();
        }
    }
}
