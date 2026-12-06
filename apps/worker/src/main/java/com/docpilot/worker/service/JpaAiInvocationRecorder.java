package com.docpilot.worker.service;

import com.docpilot.ai.AiInvocationRecorder;
import com.docpilot.domain.AiInvocation;
import com.docpilot.domain.AiOperation;
import com.docpilot.persistence.AiInvocationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Stores one {@code ai_invocations} row per model call (finding F-19: no token/cost tracking). The calls run outside
 * any transaction, so each row is its own short transaction; a failed write is logged and never fails the pipeline.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JpaAiInvocationRecorder implements AiInvocationRecorder {

    private final AiInvocationRepository repository;

    @Override
    public void record(Invocation invocation) {
        try {
            AiOperation operation = AiOperation.valueOf(invocation.task().name());
            AiInvocation row = invocation.succeeded()
                    ? AiInvocation.succeeded(operation, invocation.promptVersion(), invocation.model(),
                            invocation.documentId(), invocation.communicationId(), invocation.usage().tokensIn(),
                            invocation.usage().tokensOut(), invocation.usage().latencyMs(), invocation.usage().costUsd(),
                            invocation.correlationId())
                    : AiInvocation.failed(operation, invocation.promptVersion(), invocation.model(),
                            invocation.documentId(), invocation.communicationId(), invocation.usage().latencyMs(),
                            invocation.error(), invocation.correlationId());
            repository.save(row);
        } catch (RuntimeException e) {
            log.warn("Could not record AI invocation {} for document [{}]: {}", invocation.task(),
                    invocation.documentId(), e.getMessage());
        }
    }
}
