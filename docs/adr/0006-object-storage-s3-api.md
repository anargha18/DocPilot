# ADR-0006: Object storage through the S3 API (AWS SDK v2), RustFS locally

- **Status:** Accepted (2026-11-29)
- **Deciders:** project owner

## Context
Documents were stored with the MinIO Java client against a MinIO server. In 2025 MinIO stopped publishing community images: `minio/minio` and `minio/mc` have no tags on Docker Hub or Quay (finding F-28). A fresh clone could not start the stack. Separately, `MinioStorageService` silently fell back to an in-memory map in the API process when MinIO was unreachable, so the worker could never read those files and they were lost on restart (finding F-04).

Options considered:
1. AWS SDK v2 S3 client + any S3-compatible server locally (chosen).
2. Keep the MinIO Java client, swap only the server image.
3. Build MinIO from source into our own image.

## Decision
- The application talks to object storage only through the **S3 API with the AWS SDK v2** (`S3StorageService`). It works unchanged against AWS S3 (leave `docpilot.storage.endpoint` empty) or any S3-compatible server (set the endpoint and path-style access).
- Local development, Compose, Kubernetes and Testcontainers use **RustFS** (`rustfs/rustfs:1.0.7`, Apache-2.0), an actively maintained S3-compatible server.
- **No in-memory fallback.** Upload failures return HTTP 503; download failures make the Kafka consumer retry and then dead-letter the message. A `storage` health indicator reports reachability.
- The bucket is created by the application on startup (or lazily on first upload), so no `mc`/init container is needed.
- Transient-error retries are left to the AWS SDK's standard retry strategy (no extra retry layer, finding F-09).
- Client file names are sanitised before being used in storage keys.

## Consequences
- Storage is vendor-neutral: moving to AWS S3 in production is a configuration change.
- Interview talking point: the abstraction is the protocol (S3), not a vendor SDK; failure is explicit instead of silently degraded.
- The AWS SDK adds dependency weight (Apache HTTP client); the async Netty client is excluded.
- The SDK's default flexible checksums are set to `WHEN_REQUIRED` for compatibility with S3-compatible servers.
