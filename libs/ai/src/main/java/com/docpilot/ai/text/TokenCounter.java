package com.docpilot.ai.text;

import org.springframework.ai.tokenizer.JTokkitTokenCountEstimator;
import org.springframework.ai.tokenizer.TokenCountEstimator;

/** Token estimates for budgets (JTokkit; close to OpenAI's tokenizers, not exact for every model). */
public class TokenCounter {

    private final TokenCountEstimator estimator = new JTokkitTokenCountEstimator();

    public int count(String text) {
        return text == null || text.isEmpty() ? 0 : estimator.estimate(text);
    }
}
