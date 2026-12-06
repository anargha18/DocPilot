package com.docpilot.ai.prompt;

import org.springframework.ai.chat.prompt.PromptTemplate;

import java.util.Map;

/**
 * One version of a prompt: system + user StringTemplate files ({@code {variable}} placeholders).
 * {@link #label()} identifies exactly which text was used: {@code <id>.<version>@<fingerprint>}, where the
 * fingerprint is the first 12 hex characters of the SHA-256 of both templates, so an edit without a version bump
 * is still visible in stored provenance.
 */
public record PromptSpec(String id, String version, String systemTemplate, String userTemplate, String fingerprint) {

    public String label() {
        return id + "." + version + "@" + fingerprint;
    }

    public String renderSystem(Map<String, Object> variables) {
        return render(systemTemplate, variables);
    }

    public String renderUser(Map<String, Object> variables) {
        return render(userTemplate, variables);
    }

    private static String render(String template, Map<String, Object> variables) {
        return PromptTemplate.builder().template(template).variables(variables).build().render();
    }
}
