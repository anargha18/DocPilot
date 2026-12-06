package com.docpilot.ai;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AiPricingTest {

    private final AiPricing pricing = new AiPricing(Map.of(
            "model-a", new AiProperties.Price(new BigDecimal("0.40"), new BigDecimal("1.60")),
            "model-a-large", new AiProperties.Price(new BigDecimal("2.00"), new BigDecimal("8.00"))));

    @Test
    void costIsPerMillionTokens() {
        assertThat(pricing.cost("model-a", 1_000_000, 500_000)).isEqualByComparingTo("1.20");
        assertThat(pricing.cost("model-a", 1234, 567)).isEqualByComparingTo("0.001401");
    }

    @Test
    void datedSnapshotsUseTheLongestPrefix() {
        assertThat(pricing.cost("model-a-2026-03-01", 1_000_000, 0)).isEqualByComparingTo("0.40");
        assertThat(pricing.cost("model-a-large-2026-03-01", 1_000_000, 0)).isEqualByComparingTo("2.00");
    }

    @Test
    void unknownModelHasNoCost() {
        assertThat(pricing.cost("other", 10, 10)).isNull();
        assertThat(pricing.cost(null, 10, 10)).isNull();
    }

    @Test
    void usageSumsKeepNullCostAndJoinVersions() {
        AiUsage a = new AiUsage("m", "p.v1@a", 10, 5, 100, new BigDecimal("0.01"));
        AiUsage b = new AiUsage("m", "q.v1@b", 20, 5, 50, null);
        AiUsage total = AiUsage.sum(java.util.List.of(a, b, a));
        assertThat(total.tokensIn()).isEqualTo(40);
        assertThat(total.latencyMs()).isEqualTo(250);
        assertThat(total.promptVersion()).isEqualTo("p.v1@a+q.v1@b");
        assertThat(total.model()).isEqualTo("m");
        assertThat(total.costUsd()).isNull();
    }
}
