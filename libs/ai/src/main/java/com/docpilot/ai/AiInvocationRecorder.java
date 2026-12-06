package com.docpilot.ai;

import java.util.UUID;

/**
 * Port for storing one row per model call ({@code ai_invocations}); the worker implements it with JPA. Called
 * outside any transaction, after the call; it must not throw (a failed write is logged, the call result stands).
 */
public interface AiInvocationRecorder {

    record Invocation(AiTask task, String promptVersion, String model, UUID documentId, UUID communicationId,
                      boolean succeeded, AiUsage usage, String error, String correlationId) {
    }

    void record(Invocation invocation);

    AiInvocationRecorder NONE = invocation -> { };
}
