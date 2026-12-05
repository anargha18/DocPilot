package com.docpilot.common.domain;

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
}
