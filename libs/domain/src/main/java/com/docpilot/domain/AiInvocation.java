package com.docpilot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One model call: what it was for, which model and prompt version, tokens, latency and cost (finding F-19).
 * Append-only; failed calls are recorded too.
 */
@Getter
@Entity
@Immutable
@Table(name = "ai_invocations")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AiInvocation {

    public enum Outcome { SUCCEEDED, FAILED }

    private static final int MAX_ERROR_LENGTH = 2000;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation", nullable = false, length = 40)
    private AiOperation operation;

    @Column(name = "model", length = 100)
    private String model;

    @Column(name = "prompt_version", nullable = false, length = 120)
    private String promptVersion;

    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "communication_id")
    private UUID communicationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, length = 20)
    private Outcome outcome;

    @Column(name = "tokens_in")
    private Integer tokensIn;

    @Column(name = "tokens_out")
    private Integer tokensOut;

    @Column(name = "latency_ms", nullable = false)
    private long latencyMs;

    @Column(name = "cost_usd", precision = 12, scale = 6)
    private BigDecimal costUsd;

    @Column(name = "error", columnDefinition = "TEXT")
    private String error;

    @Column(name = "correlation_id")
    private String correlationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static AiInvocation succeeded(AiOperation operation, String promptVersion, String model, UUID documentId,
                                         UUID communicationId, Integer tokensIn, Integer tokensOut, long latencyMs,
                                         BigDecimal costUsd, String correlationId) {
        AiInvocation invocation = base(operation, promptVersion, documentId, communicationId, latencyMs, correlationId);
        invocation.outcome = Outcome.SUCCEEDED;
        invocation.model = model;
        invocation.tokensIn = tokensIn;
        invocation.tokensOut = tokensOut;
        invocation.costUsd = costUsd;
        return invocation;
    }

    public static AiInvocation failed(AiOperation operation, String promptVersion, String model, UUID documentId,
                                      UUID communicationId, long latencyMs, String error, String correlationId) {
        AiInvocation invocation = base(operation, promptVersion, documentId, communicationId, latencyMs, correlationId);
        invocation.outcome = Outcome.FAILED;
        invocation.model = model;
        invocation.error = error != null && error.length() > MAX_ERROR_LENGTH ? error.substring(0, MAX_ERROR_LENGTH) : error;
        return invocation;
    }

    private static AiInvocation base(AiOperation operation, String promptVersion, UUID documentId,
                                     UUID communicationId, long latencyMs, String correlationId) {
        AiInvocation invocation = new AiInvocation();
        invocation.operation = Objects.requireNonNull(operation, "operation");
        invocation.promptVersion = Objects.requireNonNull(promptVersion, "promptVersion");
        invocation.documentId = documentId;
        invocation.communicationId = communicationId;
        invocation.latencyMs = Math.max(0, latencyMs);
        invocation.correlationId = correlationId;
        invocation.createdAt = Instant.now();
        return invocation;
    }
}
