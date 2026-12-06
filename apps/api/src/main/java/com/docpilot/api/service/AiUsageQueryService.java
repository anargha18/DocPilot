package com.docpilot.api.service;

import com.docpilot.api.dto.AiUsageResponse;
import com.docpilot.persistence.AiInvocationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** AI cost and latency visibility (Phase 7): totals per operation and model, recent failures. */
@Service
@RequiredArgsConstructor
public class AiUsageQueryService {

    public static final int MAX_DAYS = 90;
    private static final int RECENT_FAILURES = 20;

    private final AiInvocationRepository repository;

    @Transactional(readOnly = true)
    public AiUsageResponse usage(int days) {
        Instant since = Instant.now().minus(Duration.ofDays(Math.clamp(days, 1, MAX_DAYS)));
        List<AiUsageResponse.AiOperationUsage> rows = repository.usageSince(since).stream()
                .map(r -> new AiUsageResponse.AiOperationUsage(r.operation(), r.model(), r.calls(), r.failures(),
                        zero(r.tokensIn()), zero(r.tokensOut()), r.costUsd(),
                        r.avgLatencyMs() != null ? r.avgLatencyMs() : 0))
                .toList();
        List<AiUsageResponse.AiFailedCall> failures = repository.recentFailures(since, PageRequest.of(0, RECENT_FAILURES))
                .stream()
                .map(i -> new AiUsageResponse.AiFailedCall(i.getCreatedAt(), i.getOperation(), i.getModel(),
                        i.getPromptVersion(), i.getDocumentId(), i.getError()))
                .toList();
        return new AiUsageResponse(since,
                rows.stream().mapToLong(AiUsageResponse.AiOperationUsage::calls).sum(),
                rows.stream().mapToLong(AiUsageResponse.AiOperationUsage::failures).sum(),
                rows.stream().mapToLong(AiUsageResponse.AiOperationUsage::tokensIn).sum(),
                rows.stream().mapToLong(AiUsageResponse.AiOperationUsage::tokensOut).sum(),
                rows.stream().map(AiUsageResponse.AiOperationUsage::costUsd).filter(c -> c != null)
                        .reduce(BigDecimal.ZERO, BigDecimal::add),
                rows.stream().filter(r -> r.costUsd() == null).mapToLong(AiUsageResponse.AiOperationUsage::calls).sum(),
                rows, failures);
    }

    private static long zero(Long value) {
        return value != null ? value : 0;
    }
}
