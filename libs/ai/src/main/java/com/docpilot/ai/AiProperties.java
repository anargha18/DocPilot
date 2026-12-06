package com.docpilot.ai;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code docpilot.ai.*}: limits for large documents and retrieval, active prompt versions, and model prices
 * (ADR-0011). Token numbers are estimates (JTokkit), so the budgets keep a safety margin below the model's window.
 */
@ConfigurationProperties(prefix = "docpilot.ai")
public class AiProperties {

    /** Offline deterministic model instead of OpenAI (local runs, tests). */
    private boolean mock = true;
    private final Analysis analysis = new Analysis();
    private final Generation generation = new Generation();
    /** Active version per prompt id ({@code analysis}, {@code email}, ...); missing ids use {@code v1}. */
    private Map<String, String> prompts = new LinkedHashMap<>();
    /**
     * USD per million tokens, keyed by model name or model-name prefix (the longest matching prefix wins, so
     * {@code gpt-x} also prices {@code gpt-x-2026-01-01}). Unknown models are recorded without a cost.
     */
    private Map<String, Price> pricing = new LinkedHashMap<>();

    public static class Analysis {
        /** Up to this many document tokens the analysis is one call; above it, map-reduce over sections. */
        private int singlePassMaxTokens = 12_000;
        /** Size of one section in the map step. */
        private int sectionTokens = 6_000;
        /** Documents above this are not analysed (permanent failure, no retry): bounds cost and time per document. */
        private int maxInputTokens = 150_000;
        /** Section calls running at the same time. */
        private int mapConcurrency = 4;

        public int getSinglePassMaxTokens() { return singlePassMaxTokens; }
        public void setSinglePassMaxTokens(int value) { this.singlePassMaxTokens = value; }
        public int getSectionTokens() { return sectionTokens; }
        public void setSectionTokens(int value) { this.sectionTokens = value; }
        public int getMaxInputTokens() { return maxInputTokens; }
        public void setMaxInputTokens(int value) { this.maxInputTokens = value; }
        public int getMapConcurrency() { return mapConcurrency; }
        public void setMapConcurrency(int value) { this.mapConcurrency = value; }
    }

    public static class Generation {
        /** If the whole document fits in this many tokens, every chunk is a source (no retrieval needed). */
        private int wholeDocumentMaxTokens = 6_000;
        /** Most sources given to the model when retrieving from a larger document. */
        private int maxSources = 8;
        /** Chunks fetched per retrieval query (summary and each key fact are queries). */
        private int perQueryTopK = 3;
        /** Key facts used as retrieval queries. */
        private int maxFactQueries = 5;

        public int getWholeDocumentMaxTokens() { return wholeDocumentMaxTokens; }
        public void setWholeDocumentMaxTokens(int value) { this.wholeDocumentMaxTokens = value; }
        public int getMaxSources() { return maxSources; }
        public void setMaxSources(int value) { this.maxSources = value; }
        public int getPerQueryTopK() { return perQueryTopK; }
        public void setPerQueryTopK(int value) { this.perQueryTopK = value; }
        public int getMaxFactQueries() { return maxFactQueries; }
        public void setMaxFactQueries(int value) { this.maxFactQueries = value; }
    }

    public record Price(BigDecimal inputPerMillion, BigDecimal outputPerMillion) {
    }

    public boolean isMock() { return mock; }
    public void setMock(boolean mock) { this.mock = mock; }
    public Analysis getAnalysis() { return analysis; }
    public Generation getGeneration() { return generation; }
    public Map<String, String> getPrompts() { return prompts; }
    public void setPrompts(Map<String, String> prompts) { this.prompts = prompts; }
    public Map<String, Price> getPricing() { return pricing; }
    public void setPricing(Map<String, Price> pricing) { this.pricing = pricing; }
}
