package com.docpilot.persistence;

import com.docpilot.domain.testsupport.DomainFixtures;

import com.docpilot.persistence.testsupport.PostgresIntegrationTest;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class DocumentRepositoryTest extends PostgresIntegrationTest {

    @Autowired
    private DocumentRepository documentRepository;

    @Test
    @DisplayName("Should persist and retrieve an uploaded document with timestamps")
    void shouldPersistAndRetrieveDocument() {
        Document saved = documentRepository.save(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "annual-report-2025.pdf",
                "documents/2025/annual-report.pdf", "application/pdf", 2048576L, "a".repeat(64), "corr-1"));

        assertThat(saved.getId()).isNotNull();
        assertThat(saved.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(saved.getContentType()).isEqualTo("application/pdf");
        assertThat(saved.getFileSize()).isEqualTo(2048576L);
        assertThat(saved.getChecksumSha256()).hasSize(64);
        assertThat(saved.getCreatedAt()).isNotNull();
        assertThat(saved.getUpdatedAt()).isNotNull();

        Optional<Document> fetched = documentRepository.findById(saved.getId());
        assertThat(fetched).isPresent();
        assertThat(fetched.get().getFilename()).isEqualTo("annual-report-2025.pdf");
    }

    @Test
    @DisplayName("Should persist every lifecycle state: UPLOADED -> PROCESSING -> FAILED -> PROCESSING -> READY")
    void shouldPersistLifecycleStates() {
        Document document = documentRepository.save(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "q3-update.docx", "documents/q3-update.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document", 102400L, null, null));
        assertThat(documentRepository.findByStatus(DocumentStatus.UPLOADED)).extracting(Document::getId).contains(document.getId());

        document.startProcessing();
        document = documentRepository.saveAndFlush(document);
        document.markFailed("extraction failed");
        document = documentRepository.saveAndFlush(document);
        assertThat(document.getFailureReason()).isEqualTo("extraction failed");

        document.startProcessing();
        document.markReady();
        document = documentRepository.saveAndFlush(document);

        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
        assertThat(document.getFailureReason()).isNull();
        assertThat(documentRepository.findByStatus(DocumentStatus.READY)).extracting(Document::getId).contains(document.getId());
    }

    @Test
    @DisplayName("Should list documents newest first")
    void shouldFindAllNewestFirst() {
        Document doc1 = documentRepository.saveAndFlush(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "doc1.pdf", "key1", "application/pdf", 5000L, null, null));
        Document doc2 = documentRepository.saveAndFlush(Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "doc2.pdf", "key2", "application/pdf", 6000L, null, null));

        List<Document> ordered = documentRepository.findAllByOrderByCreatedAtDesc();

        assertThat(ordered.indexOf(doc2)).isLessThan(ordered.indexOf(doc1));
    }
}
