package com.docpilot.ai.prompt;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PromptCatalogTest {

    @Test
    void everyPromptHasAV1WithAStableFingerprint() {
        PromptCatalog catalog = new PromptCatalog(Map.of());
        for (String id : PromptCatalog.ALL) {
            PromptSpec spec = catalog.active(id);
            assertThat(spec.label()).matches(id.replace("-", "\\-") + "\\.v1@[0-9a-f]{12}");
            assertThat(new PromptCatalog(Map.of()).active(id).fingerprint()).isEqualTo(spec.fingerprint());
            assertThat(spec.systemTemplate()).containsIgnoringCase("untrusted");
        }
    }

    @Test
    void renderingKeepsDocumentTextLiteral() {
        PromptSpec analysis = new PromptCatalog(Map.of()).active(PromptCatalog.ANALYSIS);
        String rendered = analysis.renderUser(Map.of("document", "<document>\nprice {x} and $y\n</document>"));
        assertThat(rendered).contains("price {x} and $y");
    }

    @Test
    void anUnknownConfiguredVersionFailsAtStartup() {
        assertThatThrownBy(() -> new PromptCatalog(Map.of("email", "v99")))
                .hasMessageContaining("prompts/email/v99/system.st");
    }
}
