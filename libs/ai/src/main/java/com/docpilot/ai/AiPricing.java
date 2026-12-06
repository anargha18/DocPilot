package com.docpilot.ai;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/** Cost of a call from the configured price list ({@code docpilot.ai.pricing}); null for an unknown model. */
public class AiPricing {

    private static final BigDecimal MILLION = BigDecimal.valueOf(1_000_000);

    private final Map<String, AiProperties.Price> prices;

    public AiPricing(Map<String, AiProperties.Price> prices) {
        this.prices = Map.copyOf(prices);
    }

    public BigDecimal cost(String model, int tokensIn, int tokensOut) {
        AiProperties.Price price = priceFor(model);
        if (price == null || price.inputPerMillion() == null || price.outputPerMillion() == null) {
            return null;
        }
        return price.inputPerMillion().multiply(BigDecimal.valueOf(tokensIn))
                .add(price.outputPerMillion().multiply(BigDecimal.valueOf(tokensOut)))
                .divide(MILLION, 6, RoundingMode.HALF_UP);
    }

    /** Exact name first, then the longest configured prefix (dated model snapshots). */
    private AiProperties.Price priceFor(String model) {
        if (model == null) {
            return null;
        }
        AiProperties.Price exact = prices.get(model);
        if (exact != null) {
            return exact;
        }
        String best = null;
        for (String key : prices.keySet()) {
            if (model.startsWith(key) && (best == null || key.length() > best.length())) {
                best = key;
            }
        }
        return best != null ? prices.get(best) : null;
    }
}
