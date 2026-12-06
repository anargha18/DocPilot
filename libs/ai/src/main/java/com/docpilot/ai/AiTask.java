package com.docpilot.ai;

/** What a model call is for. Mirrors the {@code ai_invocations.operation} values. */
public enum AiTask {
    ANALYSIS,
    ANALYSIS_SECTION,
    ANALYSIS_MERGE,
    EMAIL_GENERATION,
    SOCIAL_GENERATION
}
