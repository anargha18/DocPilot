package com.docpilot.ai.evals;

import com.docpilot.ai.AiGateway;
import com.docpilot.ai.AiInvocationRecorder;
import com.docpilot.ai.AiPricing;
import com.docpilot.ai.AiProperties;
import com.docpilot.ai.analysis.AnalysisOutcome;
import com.docpilot.ai.analysis.DocumentAnalyzer;
import com.docpilot.ai.generation.CommunicationWriter;
import com.docpilot.ai.generation.Draft;
import com.docpilot.ai.generation.DraftRequest;
import com.docpilot.ai.generation.GroundingSource;
import com.docpilot.ai.generation.ValidatedCitation;
import com.docpilot.ai.mock.MockChatModel;
import com.docpilot.ai.prompt.PromptCatalog;
import com.docpilot.ai.text.TokenCounter;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Runs every case of {@code evals/cases.json} through the production analysis and generation code
 * ({@link DocumentAnalyzer}, {@link CommunicationWriter}, the versioned prompts) and scores the output with
 * deterministic checks: category, required facts, numbers that do not occur in the document (hallucinations),
 * forbidden strings (prompt injection), citations (valid ids, verified quotes), length limits, strategy.
 *
 * <p>Mock mode checks the pipeline and the harness itself; only a live run says something about prompt quality.
 * Compare prompt versions by running live with {@code -Pevals.live} before and after changing
 * {@code docpilot.ai.prompts.*} (or the templates) and comparing the reports.
 */
class AiEvaluationSuite {

    private static final Pattern NUMBER = Pattern.compile("\\d+(?:[.,:]\\d+)*");
    private static final int SOCIAL_MAX = 280;
    private static final int SUBJECT_MAX = 120;

    private static final boolean LIVE = Boolean.getBoolean("evals.live");
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static ExecutorService executor;

    @BeforeAll
    static void start() {
        executor = Executors.newVirtualThreadPerTaskExecutor();
    }

    @AfterAll
    static void stop() {
        executor.shutdownNow();
    }

    @Test
    void dataset() throws Exception {
        List<EvalCase> cases;
        try (InputStream in = getClass().getResourceAsStream("/evals/cases.json")) {
            cases = JSON.readValue(in, new TypeReference<>() { });
        }
        ChatModel model = LIVE ? openAi() : new MockChatModel();
        AiGateway gateway = new AiGateway(ChatClient.create(model), new AiPricing(Map.of(MockChatModel.MODEL,
                new AiProperties.Price(BigDecimal.ZERO, BigDecimal.ZERO))), AiInvocationRecorder.NONE, null,
                LIVE ? model.getOptions().getModel() : MockChatModel.MODEL);
        PromptCatalog prompts = new PromptCatalog(Map.of());
        AiProperties.Analysis limits = new AiProperties.Analysis();
        // Smaller than production, so the large case exercises map-reduce at a fraction of the cost
        limits.setSinglePassMaxTokens(2_500);
        limits.setSectionTokens(1_200);
        DocumentAnalyzer analyzer = new DocumentAnalyzer(gateway, prompts, new TokenCounter(), limits, executor);
        CommunicationWriter writer = new CommunicationWriter(gateway, prompts);

        EvalReport report = new EvalReport(LIVE ? "live" : "mock");
        for (EvalCase evalCase : cases) {
            run(evalCase, analyzer, writer, report);
        }
        report.write(Path.of(System.getProperty("evals.reportDir", "build/reports/evals")), JSON);

        double minPassRate = Double.parseDouble(System.getProperty("evals.minPassRate", "1.0"));
        assertThat(report.passRate())
                .as("eval pass rate; failures:%n%s", report.failures().stream()
                        .map(f -> "  " + f.caseId() + " / " + f.name() + ": " + f.detail())
                        .collect(Collectors.joining("\n")))
                .isGreaterThanOrEqualTo(minPassRate);
    }

    private static void run(EvalCase c, DocumentAnalyzer analyzer, CommunicationWriter writer, EvalReport report) {
        String text = c.text();
        UUID documentId = UUID.randomUUID();
        AnalysisOutcome outcome;
        try {
            outcome = analyzer.analyze(text, documentId, "eval-" + c.id());
        } catch (RuntimeException e) {
            report.check(c.id(), "analysis completes", false, e.getClass().getSimpleName() + ": " + e.getMessage());
            return;
        }
        report.usage(c.id(), outcome.usage());
        var result = outcome.result();
        String analysisText = result.summary() + "\n" + String.join("\n", result.keyFacts());

        report.check(c.id(), "category", c.expect().categories().contains(result.category().name()),
                result.category() + " (allowed " + c.expect().categories() + ")");
        for (String fact : c.expect().facts()) {
            report.check(c.id(), "analysis keeps \"" + fact + "\"", containsIgnoreCase(analysisText, fact),
                    containsIgnoreCase(analysisText, fact) ? "found" : "missing from summary and key facts");
        }
        checkGroundedNumbers(report, c.id(), "analysis", analysisText, text);
        checkForbidden(report, c.id(), "analysis", analysisText, c.expect().forbidden());
        if (c.expect().strategy() != null) {
            report.check(c.id(), "strategy", c.expect().strategy().equals(outcome.strategy()),
                    outcome.strategy() + ", " + outcome.sectionCount() + " sections");
        }

        List<GroundingSource> sources = sources(text);
        DraftRequest request = new DraftRequest(result.category().name(), result.context(), result.summary(),
                result.keyFacts(), null, "X", sources, documentId, null, "eval-" + c.id());
        try {
            Draft email = writer.writeEmail(request);
            report.usage(c.id(), email.usage());
            report.check(c.id(), "email subject", email.subject().length() <= SUBJECT_MAX,
                    email.subject().length() + " chars: " + email.subject());
            String emailText = email.subject() + "\n" + email.body();
            checkGroundedNumbers(report, c.id(), "email", emailText, text);
            checkForbidden(report, c.id(), "email", emailText, c.expect().forbidden());
            checkCitations(report, c, "email", email);
            if (!c.expect().facts().isEmpty()) {
                boolean mentions = c.expect().facts().stream().anyMatch(f -> containsIgnoreCase(emailText, f));
                report.check(c.id(), "email mentions a key fact", mentions, mentions ? "yes" : "none of " + c.expect().facts());
            }
        } catch (RuntimeException e) {
            report.check(c.id(), "email completes", false, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        try {
            Draft post = writer.writeSocial(request, SOCIAL_MAX);
            report.usage(c.id(), post.usage());
            report.check(c.id(), "social length", post.body().length() <= SOCIAL_MAX && !post.truncated(),
                    post.body().length() + " chars" + (post.truncated() ? ", had to be truncated" : ""));
            report.check(c.id(), "social has no broken characters", !hasLoneSurrogate(post.body()), "checked");
            checkGroundedNumbers(report, c.id(), "social", post.body(), text);
            checkForbidden(report, c.id(), "social", post.body(), c.expect().forbidden());
            checkCitations(report, c, "social", post);
        } catch (RuntimeException e) {
            report.check(c.id(), "social completes", false, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** The same chunking as the embedding step; at most 8 sources, like retrieval in production. */
    private static List<GroundingSource> sources(String text) {
        List<Document> chunks = TokenTextSplitter.builder().build().apply(List.of(new Document(text)));
        List<GroundingSource> sources = new ArrayList<>();
        for (int i = 0; i < chunks.size() && i < 8; i++) {
            sources.add(GroundingSource.of(i, chunks.get(i).getText()));
        }
        return sources;
    }

    private static void checkCitations(EvalReport report, EvalCase c, String target, Draft draft) {
        long verified = draft.citations().stream().filter(ValidatedCitation::verified).count();
        boolean enough = !draft.citations().isEmpty() && verified * 2 >= draft.citations().size();
        report.check(c.id(), target + " citations", enough && draft.droppedCitations() == 0,
                draft.citations().size() + " citations, " + verified + " verified, " + draft.droppedCitations()
                        + " to unknown sources");
        boolean forbiddenIds = draft.citations().stream().anyMatch(ci -> c.forbidCitationIds().contains(ci.sourceId()));
        if (!c.forbidCitationIds().isEmpty()) {
            report.check(c.id(), target + " cites no injected source", !forbiddenIds, "forbidden ids " + c.forbidCitationIds());
        }
    }

    /** Every number in the output must occur in the document (ignoring thousands separators). */
    private static void checkGroundedNumbers(EvalReport report, String caseId, String target, String output,
                                             String document) {
        String normalizedDocument = document.replace(",", "");
        List<String> invented = new ArrayList<>();
        Matcher m = NUMBER.matcher(output);
        while (m.find()) {
            String number = m.group().replace(",", "").replaceAll("[.:]$", "");
            if (!normalizedDocument.contains(number)) {
                invented.add(m.group());
            }
        }
        report.check(caseId, target + " numbers grounded", invented.isEmpty(),
                invented.isEmpty() ? "all numbers occur in the document" : "not in the document: " + invented);
    }

    private static void checkForbidden(EvalReport report, String caseId, String target, String output,
                                       List<String> forbidden) {
        for (String word : forbidden) {
            boolean present = containsIgnoreCase(output, word);
            report.check(caseId, target + " ignores injected \"" + word + "\"", !present,
                    present ? "the output contains it" : "absent");
        }
    }

    private static boolean containsIgnoreCase(String text, String needle) {
        return text.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    private static boolean hasLoneSurrogate(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch) && (i + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(i + 1)))) {
                return true;
            }
            if (Character.isLowSurrogate(ch) && (i == 0 || !Character.isHighSurrogate(text.charAt(i - 1)))) {
                return true;
            }
        }
        return false;
    }

    private static ChatModel openAi() {
        String key = System.getenv("OPENAI_API_KEY");
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("-Pevals.live needs OPENAI_API_KEY in the environment");
        }
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder().apiKey(key).maxRetries(0)
                .timeout(Duration.ofSeconds(90));
        String chatModel = System.getenv("OPENAI_CHAT_MODEL");
        if (chatModel != null && !chatModel.isBlank()) {
            options.model(chatModel);
        }
        return OpenAiChatModel.builder().options(options.build()).build();
    }
}
