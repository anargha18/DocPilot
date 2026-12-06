package com.docpilot.domain;

/** What a model call was for; one {@link AiInvocation} row per call. */
public enum AiOperation {
    /** Whole-document analysis in one call (the document fits the context budget). */
    ANALYSIS,
    /** Map step for a large document: notes for one section. */
    ANALYSIS_SECTION,
    /** Reduce step for a large document: merges section notes into the analysis. */
    ANALYSIS_MERGE,
    EMAIL_GENERATION,
    SOCIAL_GENERATION
}
