package com.docpilot.ai;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Model, prompt version, tokens, latency and cost of one call, or the total of several ({@link #plus}).
 * {@code costUsd} is null if any call had no configured price.
 */
public record AiUsage(String model, String promptVersion, int tokensIn, int tokensOut, long latencyMs,
                      BigDecimal costUsd) {

    public static final AiUsage NONE = new AiUsage(null, null, 0, 0, 0, BigDecimal.ZERO);

    /** Sum of two usages; distinct models and prompt versions are joined with {@code +}. */
    public AiUsage plus(AiUsage other) {
        if (this == NONE) {
            return other;
        }
        if (other == NONE) {
            return this;
        }
        BigDecimal cost = costUsd == null || other.costUsd == null ? null : costUsd.add(other.costUsd);
        return new AiUsage(join(model, other.model), join(promptVersion, other.promptVersion),
                tokensIn + other.tokensIn, tokensOut + other.tokensOut, latencyMs + other.latencyMs, cost);
    }

    public static AiUsage sum(List<AiUsage> usages) {
        AiUsage total = NONE;
        for (AiUsage usage : usages) {
            total = total.plus(usage);
        }
        return total;
    }

    private static String join(String a, String b) {
        if (a == null) return b;
        if (b == null) return a;
        Set<String> parts = new LinkedHashSet<>(List.of(a.split("\\+")));
        parts.addAll(List.of(b.split("\\+")));
        return String.join("+", parts);
    }
}
