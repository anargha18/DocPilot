package com.docpilot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.Objects;

/** The AI analysis of a document (1:1). Re-analysis overwrites it through {@link #update}. */
@Getter
@Entity
@Table(name = "document_analyses")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentAnalysis extends BaseEntity {

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false, unique = true, updatable = false)
    private Document document;

    @Column(name = "summary", columnDefinition = "TEXT", nullable = false)
    private String summary;

    @Column(name = "extracted_context", columnDefinition = "TEXT")
    private String extractedContext;

    @Column(name = "category", length = 100)
    private String category;

    /** JSON array of strings. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "key_facts", columnDefinition = "jsonb", nullable = false)
    private String keyFactsJson;

    /** The complete structured model output, kept for debugging and re-processing. */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_extraction_json", columnDefinition = "jsonb")
    private String rawExtractionJson;

    /** Provenance (Phase 7, F-19): which model and prompt version produced the analysis, and how. */
    @Column(name = "model", length = 100)
    private String model;

    @Column(name = "prompt_version", length = 120)
    private String promptVersion;

    /** {@code SINGLE_PASS} or {@code MAP_REDUCE} (large documents). */
    @Column(name = "strategy", length = 20)
    private String strategy;

    @Column(name = "section_count")
    private Integer sectionCount;

    @Column(name = "tokens_in")
    private Integer tokensIn;

    @Column(name = "tokens_out")
    private Integer tokensOut;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(name = "cost_usd", precision = 12, scale = 6)
    private BigDecimal costUsd;

    public static DocumentAnalysis of(Document document) {
        DocumentAnalysis analysis = new DocumentAnalysis();
        analysis.document = Objects.requireNonNull(document, "document");
        analysis.keyFactsJson = "[]";
        return analysis;
    }

    public void update(String summary, String extractedContext, String category, String keyFactsJson,
                       String rawExtractionJson) {
        if (summary == null || summary.isBlank()) {
            throw new IllegalArgumentException("Analysis summary must not be blank");
        }
        this.summary = summary;
        this.extractedContext = extractedContext;
        this.category = category;
        this.keyFactsJson = keyFactsJson != null ? keyFactsJson : "[]";
        this.rawExtractionJson = rawExtractionJson;
    }

    /** Records how this analysis was produced (totals over all model calls of the attempt). */
    public void recordProvenance(AiProvenance provenance, String strategy, int sectionCount) {
        Objects.requireNonNull(provenance, "provenance");
        this.model = provenance.model();
        this.promptVersion = provenance.promptVersion();
        this.tokensIn = provenance.tokensIn();
        this.tokensOut = provenance.tokensOut();
        this.latencyMs = provenance.latencyMs();
        this.costUsd = provenance.costUsd();
        this.strategy = strategy;
        this.sectionCount = sectionCount;
    }
}
