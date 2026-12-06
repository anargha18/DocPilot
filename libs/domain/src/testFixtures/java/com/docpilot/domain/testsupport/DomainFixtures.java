package com.docpilot.domain.testsupport;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.EmailContent;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.UUID;

/**
 * Builds domain objects in a given state through their real transition methods (entities have no public setters).
 * {@link #withId} assigns an id for unit tests that never touch a database.
 */
public final class DomainFixtures {

    /**
     * Owner of fixture documents. Integration tests on PostgreSQL get this account from the Flyway callback
     * {@code db/testdata/afterMigrate.sql} (persistence test fixtures), so documents satisfy the owner foreign key.
     */
    public static final UUID FIXTURE_OWNER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000f1");

    private DomainFixtures() {
    }

    public static Document uploadedDocument() {
        return uploadedDocument("report.txt");
    }

    public static Document uploadedDocument(String filename) {
        return uploadedDocument(FIXTURE_OWNER_ID, filename);
    }

    public static Document uploadedDocument(UUID ownerId, String filename) {
        return Document.uploaded(ownerId, filename, "documents/" + UUID.randomUUID() + "/" + filename, "text/plain", 128,
                null, "corr-" + UUID.randomUUID());
    }

    public static Document processingDocument() {
        return processingDocument(FIXTURE_OWNER_ID);
    }

    public static Document processingDocument(UUID ownerId) {
        Document document = uploadedDocument(ownerId, "report.txt");
        document.startProcessing();
        return document;
    }

    public static Document readyDocument() {
        return readyDocument("report.txt");
    }

    public static Document readyDocument(String filename) {
        return readyDocument(FIXTURE_OWNER_ID, filename);
    }

    public static Document readyDocument(UUID ownerId) {
        return readyDocument(ownerId, "report.txt");
    }

    public static Document readyDocument(UUID ownerId, String filename) {
        Document document = uploadedDocument(ownerId, filename);
        document.startProcessing();
        document.markReady();
        return document;
    }

    /** Drives an uploaded document through analysis to READY. */
    public static Document ready(Document uploaded) {
        uploaded.startProcessing();
        uploaded.markReady();
        return uploaded;
    }

    public static Document failedDocument(String reason) {
        Document document = processingDocument();
        document.markFailed(reason);
        return document;
    }

    public static Communication emailDraft(Document readyDocument) {
        return Communication.draft(readyDocument, CommunicationType.EMAIL, "Quarterly update",
                "Hello team,\n\nHere is the update.", readyDocument.getCorrelationId());
    }

    public static Communication socialDraft(Document readyDocument) {
        return Communication.draft(readyDocument, CommunicationType.SOCIAL, null, "Big news! #DocPilot",
                readyDocument.getCorrelationId());
    }

    /** A draft from whole generated text; for email a leading {@code Subject:} line becomes the subject. */
    public static Communication draftFromText(Document readyDocument, CommunicationType type, String text) {
        if (type == CommunicationType.EMAIL) {
            EmailContent email = EmailContent.parse(text);
            return Communication.draft(readyDocument, type, email.subject(), email.body(), readyDocument.getCorrelationId());
        }
        return Communication.draft(readyDocument, type, null, text, readyDocument.getCorrelationId());
    }

    public static Communication draft(Document readyDocument, CommunicationType type) {
        return type == CommunicationType.EMAIL ? emailDraft(readyDocument) : socialDraft(readyDocument);
    }

    public static Communication approved(Communication draft) {
        draft.approve(Instant.now(), FIXTURE_OWNER_ID);
        return draft;
    }

    public static Communication sending(Communication draft) {
        approved(draft).startSending();
        return draft;
    }

    public static Communication sent(Communication draft) {
        sending(draft).markSent("team@docpilot.com", "msg-1", Instant.now());
        return draft;
    }

    public static Communication failed(Communication draft, String reason) {
        sending(draft).markDeliveryFailed(reason);
        return draft;
    }

    /** Assigns an id as if the entity had been persisted (unit tests only). */
    public static <T> T withId(T entity, UUID id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    public static <T> T withId(T entity) {
        return withId(entity, UUID.randomUUID());
    }
}
