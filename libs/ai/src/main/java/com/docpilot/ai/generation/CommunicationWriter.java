package com.docpilot.ai.generation;

import com.docpilot.ai.AiCall;
import com.docpilot.ai.AiGateway;
import com.docpilot.ai.AiResult;
import com.docpilot.ai.AiTask;
import com.docpilot.ai.prompt.PromptCatalog;
import com.docpilot.ai.text.SocialText;
import com.docpilot.ai.text.UntrustedText;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Writes email and social drafts grounded in numbered sources, with citations (finding F-19). The model answers
 * with a structured record; the writer then checks the answer instead of trusting it: citations must name a
 * provided source (others are dropped), quotes are verified against the source text, the subject and body must not
 * be blank, and a social post is fitted to the limit without splitting characters.
 */
public class CommunicationWriter {

    static final int MAX_SUBJECT_CHARS = 200;
    static final int MAX_CITATIONS = 10;

    private final AiGateway gateway;
    private final PromptCatalog prompts;

    public CommunicationWriter(AiGateway gateway, PromptCatalog prompts) {
        this.gateway = gateway;
        this.prompts = prompts;
    }

    public Draft writeEmail(DraftRequest request) {
        AiResult<EmailDraft> result = gateway.call(call(AiTask.EMAIL_GENERATION, PromptCatalog.EMAIL, request, Map.of()),
                EmailDraft.class);
        EmailDraft email = result.value();
        String subject = requireText(email.subject(), "subject").replaceFirst("(?i)^subject:\\s*", "");
        if (subject.length() > MAX_SUBJECT_CHARS) {
            subject = subject.substring(0, MAX_SUBJECT_CHARS).strip();
        }
        String body = requireText(email.body(), "body");
        Validated citations = validate(email.citations(), request.sources());
        return new Draft(subject, body, citations.kept(), false, citations.dropped(), result.usage());
    }

    public Draft writeSocial(DraftRequest request, int maxChars) {
        AiResult<SocialPost> result = gateway.call(call(AiTask.SOCIAL_GENERATION, PromptCatalog.SOCIAL, request,
                Map.of("maxChars", maxChars)), SocialPost.class);
        String text = requireText(result.value().text(), "text");
        String fitted = SocialText.fit(text, maxChars);
        Validated citations = validate(result.value().citations(), request.sources());
        return new Draft(null, fitted, citations.kept(), !fitted.equals(text), citations.dropped(), result.usage());
    }

    private AiCall call(AiTask task, String promptId, DraftRequest request, Map<String, Object> extra) {
        Map<String, Object> variables = new HashMap<>(extra);
        variables.put("category", request.category() != null ? request.category() : "OTHER");
        variables.put("tone", UntrustedText.escape(request.tone() != null ? request.tone()
                : "Professional, adapted to the document category"));
        variables.put("platform", UntrustedText.escape(request.platform() != null ? request.platform() : "X"));
        variables.put("analysis", UntrustedText.notes(analysisNotes(request)));
        variables.put("sources", request.sources().isEmpty()
                ? "(no sources: write only what the analysis notes state)"
                : request.sources().stream().map(s -> UntrustedText.source(s.id(), s.text()))
                        .collect(Collectors.joining("\n\n")));
        return new AiCall(task, prompts.active(promptId), variables, request.documentId(), request.communicationId(),
                request.correlationId());
    }

    private static String analysisNotes(DraftRequest request) {
        StringBuilder notes = new StringBuilder();
        notes.append("Summary: ").append(nullToEmpty(request.summary())).append('\n');
        notes.append("Context: ").append(nullToEmpty(request.context())).append('\n');
        if (request.keyFacts() != null && !request.keyFacts().isEmpty()) {
            notes.append("Key facts:\n");
            request.keyFacts().forEach(fact -> notes.append("- ").append(fact).append('\n'));
        }
        return notes.toString();
    }

    record Validated(List<ValidatedCitation> kept, int dropped) {
    }

    static Validated validate(List<Citation> citations, List<GroundingSource> sources) {
        if (citations == null || citations.isEmpty()) {
            return new Validated(List.of(), 0);
        }
        Map<String, GroundingSource> byId = sources.stream()
                .collect(Collectors.toMap(s -> s.id().toUpperCase(Locale.ROOT), Function.identity(), (a, b) -> a,
                        LinkedHashMap::new));
        List<ValidatedCitation> kept = new ArrayList<>();
        int dropped = 0;
        for (Citation citation : citations) {
            GroundingSource source = citation != null && citation.sourceId() != null
                    ? byId.get(citation.sourceId().strip().toUpperCase(Locale.ROOT)) : null;
            if (source == null) {
                dropped++;
                continue;
            }
            String quote = citation.quote() != null ? citation.quote().strip() : "";
            boolean verified = !quote.isEmpty() && normalize(source.text()).contains(normalize(quote));
            ValidatedCitation validated = new ValidatedCitation(source.id(), source.chunkIndex(), quote, verified);
            if (!kept.contains(validated) && kept.size() < MAX_CITATIONS) {
                kept.add(validated);
            }
        }
        return new Validated(List.copyOf(kept), dropped);
    }

    /** Lower case, unified quotes/dashes, collapsed whitespace, no trailing punctuation. */
    static String normalize(String text) {
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[‘’‚‛]", "'")
                .replaceAll("[“”„‟]", "\"")
                .replaceAll("[–—]", "-")
                .replaceAll("\\s+", " ")
                .strip();
        return n.replaceAll("^[\"'.…\\s]+|[\"'.,;:…\\s]+$", "");
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("The model returned a draft without " + field);
        }
        return value.strip();
    }

    private static String nullToEmpty(String value) {
        return value != null ? value : "";
    }
}
