package com.docpilot.ai;

import com.docpilot.ai.prompt.PromptSpec;

import java.util.Map;
import java.util.UUID;

/**
 * One structured model call: the prompt version, its variables, and what it belongs to (for {@code ai_invocations}).
 * Untrusted text in {@code variables} must already be wrapped with {@link com.docpilot.ai.text.UntrustedText}.
 */
public record AiCall(AiTask task, PromptSpec prompt, Map<String, Object> variables, UUID documentId,
                     UUID communicationId, String correlationId) {
}
