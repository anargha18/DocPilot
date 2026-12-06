package com.docpilot.api.dto;

import com.docpilot.domain.AiOperation;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Model usage over a period, from {@code ai_invocations} (admin view).
 *
 * @param totalCostUsd sum over rows with a known price; calls without a price are counted in {@code unpricedCalls}
 */
public record AiUsageResponse(
        Instant since,
        long totalCalls,
        long failedCalls,
        long tokensIn,
        long tokensOut,
        BigDecimal totalCostUsd,
        long unpricedCalls,
        List<AiOperationUsage> byOperation,
        List<AiFailedCall> recentFailures
) {
    public record AiOperationUsage(
            AiOperation operation,
            @Nullable String model,
            long calls,
            long failures,
            long tokensIn,
            long tokensOut,
            @Nullable BigDecimal costUsd,
            double avgLatencyMs
    ) {
    }

    public record AiFailedCall(
            Instant at,
            AiOperation operation,
            @Nullable String model,
            String promptVersion,
            @Nullable UUID documentId,
            @Nullable String error
    ) {
    }
}
