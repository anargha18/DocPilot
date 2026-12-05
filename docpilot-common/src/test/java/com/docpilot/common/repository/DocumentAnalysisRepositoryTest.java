package com.docpilot.common.repository;

import com.docpilot.common.AbstractPostgresRepositoryTest;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.DocumentAnalysis;
import com.docpilot.common.testsupport.DomainFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class DocumentAnalysisRepositoryTest extends AbstractPostgresRepositoryTest {

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private DocumentAnalysisRepository documentAnalysisRepository;

    @Test
    @DisplayName("Should persist and retrieve document analysis (with key facts as JSONB) linked to document")
    void shouldPersistAndRetrieveAnalysis() {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("policy-handbook.pdf"));
        String rawJson = "{\"topics\": [\"Remote Work\", \"Leave Policy\"], \"sentiment\": \"formal\", \"version\": 2}";

        DocumentAnalysis analysis = DocumentAnalysis.of(doc);
        analysis.update("This handbook outlines company workplace standards and remote work policies.",
                "Internal HR Policy", "Human Resources", "[\"Remote work allowed\", \"25 days leave\"]", rawJson);
        DocumentAnalysis savedAnalysis = documentAnalysisRepository.saveAndFlush(analysis);

        assertThat(savedAnalysis.getId()).isNotNull();
        assertThat(savedAnalysis.getSummary()).contains("workplace standards");
        assertThat(savedAnalysis.getCategory()).isEqualTo("Human Resources");
        assertThat(savedAnalysis.getKeyFactsJson()).contains("25 days leave");

        Optional<DocumentAnalysis> byDocId = documentAnalysisRepository.findByDocumentId(doc.getId());
        assertThat(byDocId).isPresent();
        assertThat(byDocId.get().getDocument().getId()).isEqualTo(doc.getId());
        assertThat(documentAnalysisRepository.findByDocument(doc)).map(DocumentAnalysis::getId).contains(savedAnalysis.getId());
    }
}
