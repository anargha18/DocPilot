package com.docpilot.ai.analysis;

import com.docpilot.ai.AiProperties;
import com.docpilot.ai.AiTask;
import com.docpilot.ai.AiTestSupport;
import com.docpilot.ai.prompt.PromptCatalog;
import com.docpilot.ai.text.TokenCounter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentAnalyzerTest {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AiTestSupport.RecordingRecorder recorder = new AiTestSupport.RecordingRecorder();

    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    private DocumentAnalyzer analyzer(int singlePass, int section, int max) {
        AiProperties.Analysis limits = new AiProperties.Analysis();
        limits.setSinglePassMaxTokens(singlePass);
        limits.setSectionTokens(section);
        limits.setMaxInputTokens(max);
        limits.setMapConcurrency(3);
        return new DocumentAnalyzer(AiTestSupport.mockGateway(recorder), new PromptCatalog(Map.of()),
                new TokenCounter(), limits, executor);
    }

    @Test
    void smallDocumentIsOneCall() {
        AnalysisOutcome outcome = analyzer(12_000, 6_000, 150_000)
                .analyze("Our new policy requires 2 approvals for every payment above 10,000 EUR. It applies from 1 March.",
                        UUID.randomUUID(), null);

        assertThat(outcome.strategy()).isEqualTo(AnalysisOutcome.SINGLE_PASS);
        assertThat(outcome.sectionCount()).isEqualTo(1);
        assertThat(outcome.result().category()).isEqualTo(DocumentCategory.POLICY);
        assertThat(recorder.invocations).extracting(i -> i.task()).containsExactly(AiTask.ANALYSIS);
    }

    @Test
    void largeDocumentIsMapReducedAndKeepsFactsFromLateSections() {
        String text = IntStream.rangeClosed(1, 40)
                .mapToObj(i -> "Chapter " + i + " explains the regional plan in detail. Region " + i
                        + " budget is " + (i * 1000) + " EUR for the coming year. " + "Filler sentence about context. ".repeat(10))
                .collect(Collectors.joining("\n\n"));

        AnalysisOutcome outcome = analyzer(400, 300, 150_000).analyze(text, UUID.randomUUID(), "corr");

        assertThat(outcome.strategy()).isEqualTo(AnalysisOutcome.MAP_REDUCE);
        assertThat(outcome.sectionCount()).isGreaterThan(5);
        long sections = recorder.invocations.stream().filter(i -> i.task() == AiTask.ANALYSIS_SECTION).count();
        long merges = recorder.invocations.stream().filter(i -> i.task() == AiTask.ANALYSIS_MERGE).count();
        assertThat(sections).isEqualTo(outcome.sectionCount());
        assertThat(merges).as("notes larger than the budget are merged hierarchically").isGreaterThan(1);
        assertThat(outcome.usage().tokensIn())
                .isEqualTo(recorder.invocations.stream().mapToInt(i -> i.usage().tokensIn()).sum());
        assertThat(outcome.usage().promptVersion()).contains("analysis-section.v1@").contains("analysis-merge.v1@");
        assertThat(outcome.result().keyFacts()).isNotEmpty().allMatch(f -> f.matches(".*\\d.*"));
    }

    @Test
    void tooLargeDocumentFailsBeforeAnyCall() {
        DocumentAnalyzer analyzer = analyzer(100, 50, 200);
        String text = "word ".repeat(1_000);
        assertThatThrownBy(() -> analyzer.analyze(text, UUID.randomUUID(), null))
                .isInstanceOf(DocumentTooLargeException.class).hasMessageContaining("limit 200");
        assertThat(recorder.invocations).isEmpty();
    }
}
