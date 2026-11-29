package com.docpilot.common.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.InputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Stores documents through the S3 API (finding F-04/F-28, ADR-0006).
 * There is deliberately no in-memory fallback: if the store is unavailable, uploads fail with
 * {@link StorageException} (the API returns an error) and downloads fail so the Kafka consumer retries.
 * Transient-error retries are handled by the AWS SDK's standard retry strategy.
 */
@Slf4j
@Service
public class S3StorageService implements StorageService {

    private final S3Client s3Client;
    private final StorageProperties properties;
    private final AtomicBoolean bucketReady = new AtomicBoolean(false);

    public S3StorageService(S3Client s3Client, StorageProperties properties) {
        this.s3Client = s3Client;
        this.properties = properties;
        tryEnsureBucket(); // best effort at startup; retried lazily on first upload
    }

    @Override
    public String upload(String filename, byte[] data, String contentType) {
        ensureBucket();
        String storageKey = "documents/" + UUID.randomUUID() + "/" + sanitize(filename);
        try {
            s3Client.putObject(PutObjectRequest.builder()
                            .bucket(properties.bucket())
                            .key(storageKey)
                            .contentType(contentType)
                            .contentLength((long) data.length)
                            .build(),
                    RequestBody.fromBytes(data));
            log.debug("Stored {} bytes at [{}]", data.length, storageKey);
            return storageKey;
        } catch (SdkException e) {
            throw new StorageException("Failed to store object [" + storageKey + "]", e);
        }
    }

    @Override
    public InputStream download(String storageKey) {
        try {
            return s3Client.getObject(GetObjectRequest.builder()
                    .bucket(properties.bucket())
                    .key(storageKey)
                    .build());
        } catch (SdkException e) {
            throw new StorageException("Failed to read object [" + storageKey + "]", e);
        }
    }

    @Override
    public boolean isAvailable() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(properties.bucket()).build());
            return true;
        } catch (SdkException e) {
            return false;
        }
    }

    private void ensureBucket() {
        if (bucketReady.get()) {
            return;
        }
        try {
            createBucketIfNeeded();
        } catch (SdkException e) {
            throw new StorageException("Bucket [" + properties.bucket() + "] is not available", e);
        }
    }

    private void tryEnsureBucket() {
        try {
            createBucketIfNeeded();
        } catch (SdkException e) {
            log.warn("Object storage not reachable at startup ({}); will retry on first upload", e.getMessage());
        }
    }

    private void createBucketIfNeeded() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(properties.bucket()).build());
        } catch (NoSuchBucketException e) {
            createBucket();
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                throw e;
            }
            createBucket();
        }
        bucketReady.set(true);
    }

    private void createBucket() {
        if (!properties.createBucketIfMissing()) {
            throw new StorageException("Bucket [" + properties.bucket() + "] does not exist", null);
        }
        s3Client.createBucket(CreateBucketRequest.builder().bucket(properties.bucket()).build());
        log.info("Created bucket [{}]", properties.bucket());
    }

    /** Keeps storage keys safe: no path separators or control characters from client-supplied names. */
    static String sanitize(String filename) {
        String name = (filename == null || filename.isBlank()) ? "unnamed" : filename;
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.isBlank() || name.chars().allMatch(c -> c == '.')) {
            name = "unnamed";
        }
        return name.length() > 200 ? name.substring(name.length() - 200) : name;
    }
}
