package com.docpilot.ai.analysis;

import com.docpilot.ai.AiCall;
import com.docpilot.ai.AiGateway;
import com.docpilot.ai.AiProperties;
import com.docpilot.ai.AiResult;
import com.docpilot.ai.AiTask;
import com.docpilot.ai.AiUsage;
import com.docpilot.ai.prompt.PromptCatalog;
import com.docpilot.ai.text.TokenCounter;
import com.docpilot.ai.text.UntrustedText;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;

/**
 * Document analysis that works for any document up to {@code max-input-tokens} (finding F-19: the whole document
 * used to be sent in one prompt, overflowing the context window).
 *
 * <ul>
 *   <li>Up to {@code single-pass-max-tokens}: one call with the whole text ({@code analysis} prompt).</li>
 *   <li>Larger: map-reduce. The text is split into sections of {@code section-tokens}; each section becomes
 *       {@link SectionNotes} ({@code analysis-section}, up to {@code map-concurrency} calls at a time); the notes
 *       are merged into the final analysis ({@code analysis-merge}). If the notes themselves are too long, they are
 *       merged in batches first (hierarchical reduce).</li>
 * </ul>
 * A failed call fails the whole analysis; the Kafka error handler retries the record (no in-process retry, F-09).
 */
@Slf4j
public class DocumentAnalyzer {

    private final AiGateway gateway;
    private final PromptCatalog prompts;
    private final TokenCounter tokenCounter;
    private final AiProperties.Analysis limits;
    private final ExecutorService executor;

    public DocumentAnalyzer(AiGateway gateway, PromptCatalog prompts, TokenCounter tokenCounter,
                            AiProperties.Analysis limits, ExecutorService executor) {
        this.gateway = gateway;
        this.prompts = prompts;
        this.tokenCounter = tokenCounter;
        this.limits = limits;
        this.executor = executor;
    }

    /**
     * Checks the size before any expensive work (embedding, model calls).
     *
     * @return the estimated token count
     * @throws DocumentTooLargeException above {@code max-input-tokens}
     */
    public int requireWithinLimit(String text) {
        int tokens = tokenCounter.count(text);
        if (tokens > limits.getMaxInputTokens()) {
            throw new DocumentTooLargeException(tokens, limits.getMaxInputTokens());
        }
        return tokens;
    }

    public AnalysisOutcome analyze(String text, UUID documentId, String correlationId) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Cannot analyse empty document text");
        }
        int tokens = requireWithinLimit(text);
        if (tokens <= limits.getSinglePassMaxTokens()) {
            AiResult<DocumentAnalysisResult> result = gateway.call(new AiCall(AiTask.ANALYSIS,
                    prompts.active(PromptCatalog.ANALYSIS), Map.of("document", UntrustedText.document(text)),
                    documentId, null, correlationId), DocumentAnalysisResult.class);
            return new AnalysisOutcome(result.value().normalized(), AnalysisOutcome.SINGLE_PASS, 1, tokens,
                    result.usage());
        }

        List<String> sections = split(text);
        log.info("Document [{}] has about {} tokens: map-reduce over {} sections", documentId, tokens, sections.size());
        List<AiResult<SectionNotes>> notes = mapSections(sections, documentId, correlationId);
        List<AiUsage> usages = new ArrayList<>(notes.stream().map(AiResult::usage).toList());
        DocumentAnalysisResult merged = reduce(notes.stream().map(AiResult::value).toList(), sections.size(),
                documentId, correlationId, usages);
        return new AnalysisOutcome(merged.normalized(), AnalysisOutcome.MAP_REDUCE, sections.size(), tokens,
                AiUsage.sum(usages));
    }

    private List<String> split(String text) {
        TokenTextSplitter splitter = TokenTextSplitter.builder()
                .withChunkSize(limits.getSectionTokens())
                .withKeepSeparator(true)
                .build();
        return splitter.apply(List.of(new Document(text))).stream()
                .map(Document::getText)
                .filter(s -> s != null && !s.isBlank())
                .toList();
    }

    private List<AiResult<SectionNotes>> mapSections(List<String> sections, UUID documentId, String correlationId) {
        Semaphore permits = new Semaphore(Math.max(1, limits.getMapConcurrency()));
        List<CompletableFuture<AiResult<SectionNotes>>> futures = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            AiCall call = new AiCall(AiTask.ANALYSIS_SECTION, prompts.active(PromptCatalog.ANALYSIS_SECTION),
                    Map.of("section", UntrustedText.section(i + 1, sections.size(), sections.get(i)),
                            "index", i + 1, "total", sections.size()),
                    documentId, null, correlationId);
            futures.add(CompletableFuture.supplyAsync(() -> {
                permits.acquireUninterruptibly();
                try {
                    return gateway.call(call, SectionNotes.class);
                } finally {
                    permits.release();
                }
            }, executor));
        }
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
        } catch (CompletionException e) {
            futures.forEach(f -> f.cancel(true));
            throw e.getCause() instanceof RuntimeException runtime ? runtime : e;
        }
        return futures.stream().map(CompletableFuture::join).toList();
    }

    private DocumentAnalysisResult reduce(List<SectionNotes> notes, int sectionCount, UUID documentId,
                                          String correlationId, List<AiUsage> usages) {
        List<List<SectionNotes>> batches = batches(notes);
        if (batches.size() <= 1 || batches.size() == notes.size()) {
            return merge(notes, sectionCount, documentId, correlationId, usages);
        }
        // Hierarchical reduce: merge each batch, then merge the batch results
        List<SectionNotes> next = new ArrayList<>();
        for (List<SectionNotes> batch : batches) {
            if (batch.size() == 1) {
                next.add(batch.getFirst());
            } else {
                DocumentAnalysisResult partial = merge(batch, sectionCount, documentId, correlationId, usages);
                next.add(new SectionNotes(partial.summary(), partial.keyFacts()));
            }
        }
        return reduce(next, sectionCount, documentId, correlationId, usages);
    }

    private DocumentAnalysisResult merge(List<SectionNotes> notes, int sectionCount, UUID documentId,
                                         String correlationId, List<AiUsage> usages) {
        AiResult<DocumentAnalysisResult> result = gateway.call(new AiCall(AiTask.ANALYSIS_MERGE,
                prompts.active(PromptCatalog.ANALYSIS_MERGE),
                Map.of("notes", UntrustedText.notes(render(notes)), "total", sectionCount),
                documentId, null, correlationId), DocumentAnalysisResult.class);
        usages.add(result.usage());
        return result.value();
    }

    private List<List<SectionNotes>> batches(List<SectionNotes> notes) {
        List<List<SectionNotes>> batches = new ArrayList<>();
        List<SectionNotes> current = new ArrayList<>();
        int currentTokens = 0;
        for (SectionNotes note : notes) {
            int noteTokens = tokenCounter.count(render(List.of(note)));
            if (!current.isEmpty() && currentTokens + noteTokens > limits.getSinglePassMaxTokens()) {
                batches.add(current);
                current = new ArrayList<>();
                currentTokens = 0;
            }
            current.add(note);
            currentTokens += noteTokens;
        }
        if (!current.isEmpty()) {
            batches.add(current);
        }
        return batches;
    }

    static String render(List<SectionNotes> notes) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < notes.size(); i++) {
            SectionNotes note = notes.get(i);
            text.append("Part ").append(i + 1).append(":\nSummary: ").append(note.summary()).append('\n');
            if (note.keyFacts() != null) {
                note.keyFacts().forEach(fact -> text.append("- ").append(fact).append('\n'));
            }
            text.append('\n');
        }
        return text.toString().strip();
    }
}
