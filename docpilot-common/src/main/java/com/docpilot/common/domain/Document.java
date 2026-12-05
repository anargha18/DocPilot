package com.docpilot.common.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.Objects;

/**
 * An uploaded file and its processing lifecycle ({@link DocumentStatus}). State changes only happen through the
 * methods below, which enforce the allowed transitions (finding F-15).
 */
@Getter
@Entity
@Table(name = "documents")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Document extends BaseEntity {

    @Version
    @Column(name = "version")
    private Long version;

    @Column(name = "filename", nullable = false)
    private String filename;

    @Column(name = "storage_key", nullable = false, length = 500)
    private String storageKey;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(name = "file_size", nullable = false)
    private Long fileSize;

    @Column(name = "checksum_sha256", length = 64)
    private String checksumSha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private DocumentStatus status;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "correlation_id")
    private String correlationId;

    @Column(name = "trace_parent")
    private String traceParent;

    public static Document uploaded(String filename, String storageKey, String contentType, long fileSize,
                                    String checksumSha256, String correlationId, String traceParent) {
        Document document = new Document();
        document.filename = requireText(filename, "filename");
        document.storageKey = requireText(storageKey, "storageKey");
        document.contentType = requireText(contentType, "contentType");
        if (fileSize < 0) {
            throw new IllegalArgumentException("fileSize must not be negative");
        }
        document.fileSize = fileSize;
        document.checksumSha256 = checksumSha256;
        document.correlationId = correlationId;
        document.traceParent = traceParent;
        document.status = DocumentStatus.UPLOADED;
        return document;
    }

    /** Analysis started (or restarted after a failure or a redelivery). */
    public void startProcessing() {
        transitionTo(DocumentStatus.PROCESSING);
        this.failureReason = null;
    }

    public void markReady() {
        transitionTo(DocumentStatus.READY);
        this.failureReason = null;
    }

    public void markFailed(String reason) {
        transitionTo(DocumentStatus.FAILED);
        this.failureReason = reason;
    }

    public boolean isReady() {
        return status == DocumentStatus.READY;
    }

    /** Communications can only be generated for an analyzed document. */
    public void requireReady() {
        if (!isReady()) {
            throw new InvalidStateTransitionException("Document [" + getId() + "] is " + status
                    + "; communications can be generated once analysis has finished (READY)");
        }
    }

    /** Fills in tracing context the upload did not have (e.g. documents created before tracing existed). */
    public void adoptTraceContext(String correlationId, String traceParent) {
        if (isBlank(this.correlationId) && !isBlank(correlationId)) {
            this.correlationId = correlationId;
        }
        if (isBlank(this.traceParent) && !isBlank(traceParent)) {
            this.traceParent = traceParent;
        }
    }

    private void transitionTo(DocumentStatus target) {
        if (!status.canTransitionTo(target)) {
            throw InvalidStateTransitionException.of("Document", getId(), status, target);
        }
        this.status = target;
    }

    private static String requireText(String value, String name) {
        if (isBlank(value)) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    @Override
    public String toString() {
        return "Document[" + getId() + ", " + filename + ", " + status + "]";
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Document other && getId() != null && Objects.equals(getId(), other.getId()));
    }

    @Override
    public int hashCode() {
        return Document.class.hashCode();
    }
}
