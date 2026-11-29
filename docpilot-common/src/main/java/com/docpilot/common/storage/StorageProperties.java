package com.docpilot.common.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Object storage settings ({@code docpilot.storage.*}). Works with any S3-compatible server such as RustFS
 * (set {@code endpoint} and {@code path-style-access=true}) or with AWS S3 (set {@code endpoint} to an empty value
 * explicitly). The shipped configuration defaults to the local server, so AWS is never used by accident.
 */
@ConfigurationProperties(prefix = "docpilot.storage")
public record StorageProperties(
        String endpoint,
        String region,
        String accessKey,
        String secretKey,
        String bucket,
        Boolean pathStyleAccess,
        Boolean createBucketIfMissing
) {
    public StorageProperties {
        region = (region == null || region.isBlank()) ? "us-east-1" : region;
        bucket = (bucket == null || bucket.isBlank()) ? "docpilot-documents" : bucket;
        pathStyleAccess = pathStyleAccess == null || pathStyleAccess;
        createBucketIfMissing = createBucketIfMissing == null || createBucketIfMissing;
    }
}
