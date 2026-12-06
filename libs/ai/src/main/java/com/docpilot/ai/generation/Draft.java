package com.docpilot.ai.generation;

import com.docpilot.ai.AiUsage;

import java.util.List;

/**
 * Generated text ready to store.
 *
 * @param subject           email subject; null for social posts
 * @param truncated         the social post was longer than the limit and was shortened
 * @param droppedCitations  citations that named a source that was not provided (removed)
 */
public record Draft(String subject, String body, List<ValidatedCitation> citations, boolean truncated,
                    int droppedCitations, AiUsage usage) {
}
