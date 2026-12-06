package com.docpilot.ai.generation;

import java.util.List;
import java.util.UUID;

/** Everything the writer needs: the analysis, the user's instructions, and the grounding sources. */
public record DraftRequest(String category, String context, String summary, List<String> keyFacts, String tone,
                           String platform, List<GroundingSource> sources, UUID documentId, UUID communicationId,
                           String correlationId) {
}
