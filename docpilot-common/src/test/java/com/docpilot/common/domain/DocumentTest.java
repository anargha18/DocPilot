package com.docpilot.common.domain;

import com.docpilot.common.testsupport.DomainFixtures;
import org.junit.jupiter.api.Test;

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
    void adoptTraceContextOnlyFillsMissingValues() {
        Document withCorrelation = DomainFixtures.uploadedDocument();
        String original = withCorrelation.getCorrelationId();
        withCorrelation.adoptTraceContext("other", "00-trace-01");
        assertThat(withCorrelation.getCorrelationId()).isEqualTo(original);
        assertThat(withCorrelation.getTraceParent()).isEqualTo("00-trace-01");
    }

    @Test
    void rejectsInvalidUploads() {
        assertThatThrownBy(() -> Document.uploaded(" ", "key", "text/plain", 1, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Document.uploaded("a.txt", "key", "text/plain", -1, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
