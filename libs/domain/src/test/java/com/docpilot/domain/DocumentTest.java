package com.docpilot.domain;

import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentTest {

    @Test
    void newDocumentIsUploaded() {
        Document document = DomainFixtures.uploadedDocument();
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.UPLOADED);
        assertThat(document.isReady()).isFalse();
    }

    @Test
    void happyPathUploadedProcessingReady() {
        Document document = DomainFixtures.uploadedDocument();
        document.startProcessing();
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        document.markReady();
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
    }

    @Test
    void processingMayRestartAfterRedeliveryOrFailure() {
        Document document = DomainFixtures.processingDocument();
        document.startProcessing(); // Kafka redelivery after a crash
        document.markFailed("timeout");
        assertThat(document.getFailureReason()).isEqualTo("timeout");

        document.startProcessing(); // retry / DLQ replay
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.PROCESSING);
        assertThat(document.getFailureReason()).isNull();
    }

    @Test
    void readyIsTerminal() {
        Document document = DomainFixtures.readyDocument();
        assertThatThrownBy(document::startProcessing).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> document.markFailed("late failure")).isInstanceOf(InvalidStateTransitionException.class);
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
    }

    @Test
    void cannotBecomeReadyWithoutProcessing() {
        Document document = DomainFixtures.uploadedDocument();
        assertThatThrownBy(document::markReady).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void requireReadyRejectsUnfinishedDocuments() {
        assertThatThrownBy(() -> DomainFixtures.processingDocument().requireReady())
                .isInstanceOf(InvalidStateTransitionException.class)
                .isInstanceOf(IllegalStateException.class) // mapped to HTTP 409
                .hasMessageContaining("PROCESSING");
    }

    @Test
    void adoptCorrelationIdOnlyFillsAMissingValue() {
        Document withCorrelation = DomainFixtures.uploadedDocument();
        String original = withCorrelation.getCorrelationId();
        withCorrelation.adoptCorrelationId("other");
        assertThat(withCorrelation.getCorrelationId()).isEqualTo(original);

        Document without = Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "a.txt", "key", "text/plain", 1, null, null);
        without.adoptCorrelationId("corr-9");
        assertThat(without.getCorrelationId()).isEqualTo("corr-9");
    }

    @Test
    void rejectsInvalidUploads() {
        assertThatThrownBy(() -> Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, " ", "key", "text/plain", 1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Document.uploaded(DomainFixtures.FIXTURE_OWNER_ID, "a.txt", "key", "text/plain", -1, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyDocumentHasAnOwner() {
        UUID owner = UUID.randomUUID();
        Document document = DomainFixtures.uploadedDocument(owner, "mine.txt");
        assertThat(document.getOwnerId()).isEqualTo(owner);
        assertThat(document.isOwnedBy(owner)).isTrue();
        assertThat(document.isOwnedBy(UUID.randomUUID())).isFalse();
        assertThatThrownBy(() -> Document.uploaded(null, "a.txt", "key", "text/plain", 1, null, null))
                .isInstanceOf(NullPointerException.class);
    }
}
