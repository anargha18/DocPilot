package com.docpilot.domain;

import java.math.BigDecimal;

/**
 * Where AI output came from: model, prompt version, and the totals over the calls that produced it.
 * {@code costUsd} is null when no price is configured for the model.
 */
public record AiProvenance(String model, String promptVersion, int tokensIn, int tokensOut, long latencyMs,
                           BigDecimal costUsd) {
}
