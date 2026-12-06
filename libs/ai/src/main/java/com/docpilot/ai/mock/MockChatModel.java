package com.docpilot.ai.mock;

import com.docpilot.ai.analysis.DocumentAnalysisResult;
import com.docpilot.ai.analysis.DocumentCategory;
import com.docpilot.ai.analysis.SectionNotes;
import com.docpilot.ai.generation.Citation;
import com.docpilot.ai.generation.EmailDraft;
import com.docpilot.ai.generation.SocialPost;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import reactor.core.publisher.Flux;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Deterministic offline stand-in for the chat model ({@code docpilot.ai.mock=true}): the whole pipeline runs
 * without an OpenAI key. It answers in the shape of the requested JSON schema (analysis, section notes, email,
 * social post) and builds the answer from the tagged content of the prompt ({@code <document>}, {@code <section>},
 * {@code <notes>}, {@code <source>}), so drafts carry real, verifiable citations. It reports model
 * {@value #MODEL} and estimated token counts, so usage tracking works offline too.
 * No failure-injection hooks: tests that need failures stub the {@code chatModel} bean.
 */
public class MockChatModel implements ChatModel {

    public static final String MODEL = "docpilot-mock";

    private static final Pattern DOCUMENT = Pattern.compile("(?s)<document>(.*?)</document>");
    private static final Pattern SECTION = Pattern.compile("(?s)<section[^>]*>(.*?)</section>");
    private static final Pattern NOTES = Pattern.compile("(?s)<notes>(.*?)</notes>");
    private static final Pattern SOURCE = Pattern.compile("(?s)<source id=\"(S\\d+)\">(.*?)</source>");
    private static final Pattern MAX_CHARS = Pattern.compile("at most (\\d+) characters");
    private static final Pattern WORD = Pattern.compile("\\S+");
    /** End of a sentence, but not after common abbreviations ("Dr. Aris", "e.g. this"). */
    private static final Pattern SENTENCE_END = Pattern.compile(
            "(?<!\\b(?:Dr|Mr|Mrs|Ms|Prof|Inc|Ltd|Jr|Sr|St|vs|No|e\\.g|i\\.e)\\.)(?<=[.!?])\\s+(?=[A-Z0-9\"'])");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public ChatOptions getOptions() {
        return StructuredOutputChatOptions.builder().model(MODEL).build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        String system = text(prompt, MessageType.SYSTEM);
        String user = text(prompt, MessageType.USER);
        String schema = prompt.getOptions() instanceof StructuredOutputChatOptions structured
                && structured.getOutputSchema() != null ? structured.getOutputSchema() : user;

        Object answer;
        if (schema.contains("\"subject\"")) {
            answer = email(user);
        } else if (schema.contains("\"citations\"")) {
            answer = social(system, user);
        } else if (schema.contains("\"category\"")) {
            Matcher notes = NOTES.matcher(user);
            answer = notes.find() ? merge(unescape(notes.group(1))) : analysis(block(DOCUMENT, user));
        } else if (schema.contains("\"keyFacts\"")) {
            answer = sectionNotes(block(SECTION, user));
        } else {
            answer = Map.of("text", "OK");
        }
        String json = objectMapper.writeValueAsString(answer);
        ChatResponseMetadata metadata = ChatResponseMetadata.builder()
                .model(MODEL)
                .usage(new DefaultUsage(estimateTokens(system) + estimateTokens(user), estimateTokens(json)))
                .build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(json))), metadata);
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        return Flux.just(call(prompt));
    }

    // ----------------------------------------------------------------------------------------------------------
    // Analysis
    // ----------------------------------------------------------------------------------------------------------

    private DocumentAnalysisResult analysis(String document) {
        List<String> sentences = sentences(document);
        String summary = sentences.stream().filter(s -> s.length() >= 20).limit(2).collect(Collectors.joining(" "));
        if (summary.isBlank()) {
            summary = "Short document: " + cap(document.strip(), 200);
        }
        String context = sentences.isEmpty() ? "Internal document." : "Internal document that opens with: "
                + cap(sentences.getFirst(), 160);
        return new DocumentAnalysisResult(cap(summary, 500), context, category(document), facts(sentences, 6, 3));
    }

    private SectionNotes sectionNotes(String section) {
        List<String> sentences = sentences(section);
        String summary = sentences.isEmpty() ? "Section without text." : cap(sentences.getFirst(), 300);
        return new SectionNotes(summary, facts(sentences, 4, 1));
    }

    private DocumentAnalysisResult merge(String notes) {
        List<String> summaries = new ArrayList<>();
        List<List<String>> factsPerPart = new ArrayList<>();
        for (String line : notes.lines().toList()) {
            String trimmed = line.strip();
            if (trimmed.matches("Part \\d+:")) {
                factsPerPart.add(new ArrayList<>());
            } else if (trimmed.startsWith("Summary:")) {
                summaries.add(trimmed.substring("Summary:".length()).strip());
            } else if (trimmed.startsWith("- ")) {
                if (factsPerPart.isEmpty()) factsPerPart.add(new ArrayList<>());
                factsPerPart.getLast().add(trimmed.substring(2).strip());
            }
        }
        // Round-robin over the parts, so late sections are represented too
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (int rank = 0; ordered.size() < 10; rank++) {
            boolean any = false;
            for (List<String> facts : factsPerPart) {
                if (rank < facts.size() && ordered.size() < 10) {
                    ordered.add(facts.get(rank));
                    any = true;
                }
            }
            if (!any) break;
        }
        String summary = summaries.stream().limit(2).collect(Collectors.joining(" "));
        return new DocumentAnalysisResult(cap(summary.isBlank() ? "Long document." : summary, 500),
                "Long internal document summarised from " + summaries.size() + " parts.", category(notes),
                List.copyOf(ordered));
    }

    private static List<String> facts(List<String> sentences, int max, int min) {
        LinkedHashSet<String> facts = new LinkedHashSet<>();
        sentences.stream().filter(MockChatModel::hasDigit).limit(max).forEach(facts::add);
        sentences.stream().filter(s -> s.length() >= 20).takeWhile(s -> facts.size() < min).forEach(facts::add);
        return List.copyOf(facts);
    }

    private static DocumentCategory category(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        if (containsAny(lower, "policy", "compliance", "guideline", "must not")) return DocumentCategory.POLICY;
        if (containsAny(lower, "revenue", "budget", "quarter", "financial", "profit")) return DocumentCategory.FINANCIAL;
        if (containsAny(lower, "announce", "launch", "press release", "pleased to")) return DocumentCategory.ANNOUNCEMENT;
        if (containsAny(lower, "architecture", "engineering", "technical", "system", "api")) return DocumentCategory.TECHNICAL;
        if (containsAny(lower, "marketing", "campaign", "brand")) return DocumentCategory.MARKETING;
        if (containsAny(lower, "memo", "to all staff")) return DocumentCategory.MEMO;
        return DocumentCategory.REPORT;
    }

    // ----------------------------------------------------------------------------------------------------------
    // Drafts
    // ----------------------------------------------------------------------------------------------------------

    private EmailDraft email(String user) {
        Map<String, String> sources = sources(user);
        String summary = analysisField(user, "Summary:");
        List<String> points = new ArrayList<>();
        List<Citation> citations = new ArrayList<>();
        // Up to three points: sentences with figures first, then the opening sentences; each cites its source
        for (boolean needDigit : new boolean[] {true, false}) {
            for (Map.Entry<String, String> entry : sources.entrySet()) {
                for (String sentence : sentences(entry.getValue())) {
                    if (points.size() < 3 && sentence.length() >= 20 && !points.contains(sentence)
                            && (!needDigit || hasDigit(sentence))) {
                        points.add(sentence);
                        citations.add(new Citation(entry.getKey(), firstWords(sentence, 25)));
                    }
                }
            }
        }
        if (points.isEmpty()) {
            points.addAll(analysisFacts(user));
        }
        String subject = "Update: " + cap(firstWords(summary.isBlank() ? "document summary" : summary, 10), 100);
        StringBuilder body = new StringBuilder("Hello team,\n\n");
        body.append(summary.isBlank() ? "Here is a short update." : summary).append("\n\nKey points:\n");
        points.forEach(point -> body.append("- ").append(point).append('\n'));
        body.append("\nBest regards,\nDocPilot Communications");
        return new EmailDraft(subject, body.toString(), citations);
    }

    private SocialPost social(String system, String user) {
        Matcher max = MAX_CHARS.matcher(system);
        int maxChars = max.find() ? Integer.parseInt(max.group(1)) : 280;
        Map<String, String> sources = sources(user);
        String sourceId = null;
        String fact = null;
        // The first sentence with a figure; otherwise the first sentence of the first source
        outer:
        for (boolean needDigit : new boolean[] {true, false}) {
            for (Map.Entry<String, String> entry : sources.entrySet()) {
                for (String sentence : sentences(entry.getValue())) {
                    if (!needDigit || hasDigit(sentence)) {
                        fact = sentence;
                        sourceId = entry.getKey();
                        break outer;
                    }
                }
            }
        }
        if (fact == null) {
            fact = analysisField(user, "Summary:");
        }
        String hashtags = " #DocPilot #Update";
        String text = firstWordsWithin(fact, maxChars - 10 - hashtags.length()) + hashtags;
        List<Citation> citations = sourceId != null ? List.of(new Citation(sourceId, firstWords(fact, 25))) : List.of();
        return new SocialPost(text, citations);
    }

    private static Map<String, String> sources(String user) {
        Map<String, String> sources = new LinkedHashMap<>();
        Matcher m = SOURCE.matcher(user);
        while (m.find()) {
            sources.put(m.group(1), unescape(m.group(2)).strip());
        }
        return sources;
    }

    private static String analysisField(String user, String prefix) {
        String notes = block(NOTES, user);
        return notes.lines().map(String::strip).filter(l -> l.startsWith(prefix))
                .map(l -> l.substring(prefix.length()).strip()).findFirst().orElse("");
    }

    private static List<String> analysisFacts(String user) {
        return block(NOTES, user).lines().map(String::strip).filter(l -> l.startsWith("- "))
                .map(l -> l.substring(2)).limit(3).toList();
    }

    // ----------------------------------------------------------------------------------------------------------
    // Text helpers
    // ----------------------------------------------------------------------------------------------------------

    private static String text(Prompt prompt, MessageType type) {
        return prompt.getInstructions().stream().filter(m -> m.getMessageType() == type).map(Message::getText)
                .filter(t -> t != null).collect(Collectors.joining("\n"));
    }

    private static String block(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.find() ? unescape(m.group(1)).strip() : text;
    }

    private static String unescape(String text) {
        return text.replace("&lt;", "<");
    }

    static List<String> sentences(String text) {
        List<String> sentences = new ArrayList<>();
        for (String line : text.split("\\n+")) {
            // Markup is not prose: the mock un-escapes delimiter text, so drop tags before picking sentences
            String cleaned = line.replaceAll("<[^>]{0,80}>", " ")
                    .replaceFirst("^\\s*([-*•]|\\d+[.)])\\s+", "").strip();
            for (String sentence : SENTENCE_END.split(cleaned)) {
                if (sentence.strip().length() >= 3) {
                    sentences.add(sentence.strip());
                }
            }
        }
        return sentences;
    }

    private static String firstWords(String text, int words) {
        Matcher m = WORD.matcher(text);
        int end = 0;
        for (int count = 0; count < words && m.find(); count++) {
            end = m.end();
        }
        return text.substring(0, end);
    }

    private static String firstWordsWithin(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        Matcher m = WORD.matcher(text);
        int end = 0;
        while (m.find() && m.end() <= maxChars) {
            end = m.end();
        }
        return text.substring(0, end);
    }

    private static String cap(String text, int max) {
        return text.length() <= max ? text : firstWordsWithin(text, max);
    }

    private static boolean hasDigit(String text) {
        return text.chars().anyMatch(Character::isDigit);
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) return true;
        }
        return false;
    }

    private static int estimateTokens(String text) {
        return text == null ? 0 : (text.length() + 3) / 4;
    }
}
