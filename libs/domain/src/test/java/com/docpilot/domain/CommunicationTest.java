package com.docpilot.domain;

import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommunicationTest {

    private final Document readyDocument = DomainFixtures.readyDocument();

    @Test
    void draftRequiresReadyDocument() {
        assertThatThrownBy(() -> Communication.draft(DomainFixtures.processingDocument(), CommunicationType.EMAIL,
                "s", "b", null)).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void requestStartsWithoutTextAndGenerationCompletesIt() {
        Communication comm = Communication.request(readyDocument, CommunicationType.EMAIL, " formal ", "", "corr");

        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.REQUESTED);
        assertThat(comm.getBody()).isNull();
        assertThat(comm.getTone()).isEqualTo("formal");
        assertThat(comm.getTargetPlatform()).isNull();
        assertThatThrownBy(() -> comm.approve(Instant.now(), DomainFixtures.FIXTURE_OWNER_ID)).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> comm.completeGeneration("s", "b")).isInstanceOf(InvalidStateTransitionException.class);

        comm.startGeneration();
        comm.startGeneration(); // Kafka redelivery
        comm.completeGeneration("Subject", "Body");

        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(comm.getGenerationAttempts()).isEqualTo(2);
        assertThat(comm.getRevisions()).singleElement()
                .satisfies(r -> assertThat(r.getSource()).isEqualTo(RevisionSource.GENERATED));
    }

    @Test
    void generationFailureCanBeRetriedByKafkaOrByTheUser() {
        Communication comm = Communication.request(readyDocument, CommunicationType.SOCIAL, null, null, null);
        comm.startGeneration();
        comm.markGenerationFailed("LLM timeout");
        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.GENERATION_FAILED);
        assertThat(comm.getFailureReason()).isEqualTo("LLM timeout");

        comm.startGeneration(); // Kafka retry
        assertThat(comm.getFailureReason()).isNull();
        comm.markGenerationFailed("LLM timeout again");

        comm.retryGeneration(); // user retry after the DLQ
        assertThat(comm.getStatus()).isEqualTo(CommunicationStatus.REQUESTED);
        assertThatThrownBy(comm::retryGeneration).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void requestRequiresReadyDocument() {
        assertThatThrownBy(() -> Communication.request(DomainFixtures.processingDocument(), CommunicationType.EMAIL,
                null, null, null)).isInstanceOf(InvalidStateTransitionException.class);
    }

    @Test
    void draftStoresStructuredContentAndFirstRevision() {
        Communication email = DomainFixtures.emailDraft(readyDocument);

        assertThat(email.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(email.getSubject()).isEqualTo("Quarterly update");
        assertThat(email.getRevisions()).singleElement().satisfies(revision -> {
            assertThat(revision.getRevisionNumber()).isEqualTo(1);
            assertThat(revision.getSource()).isEqualTo(RevisionSource.GENERATED);
        });
    }

    @Test
    void socialPostsHaveNoSubjectAndAtMost280Characters() {
        Communication social = Communication.draft(readyDocument, CommunicationType.SOCIAL, "ignored", "Post", null);
        assertThat(social.getSubject()).isNull();

        assertThatThrownBy(() -> social.edit(null, "x".repeat(281))).isInstanceOf(IllegalArgumentException.class);
        assertThat(social.getEditCount()).isZero(); // a rejected edit does not use up the edit
    }

    @Test
    void exactlyOneEditIsAllowedAndKeepsTheDraftState() {
        Communication email = DomainFixtures.emailDraft(readyDocument);

        email.edit(null, "  New body  ");

        assertThat(email.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(email.getBody()).isEqualTo("New body");
        assertThat(email.getSubject()).isEqualTo("Quarterly update"); // null subject keeps the current one
        assertThat(email.getEditCount()).isEqualTo(1);
        assertThat(email.getRevisions()).extracting(CommunicationRevision::getSource)
                .containsExactly(RevisionSource.GENERATED, RevisionSource.USER_EDIT);
        assertThatThrownBy(() -> email.edit("Again", "Again")).isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("already been edited once");
    }

    @Test
    void blankEditIsRejected() {
        assertThatThrownBy(() -> DomainFixtures.emailDraft(readyDocument).edit(null, "   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void approvalAndDeliveryLifecycle() {
        Communication email = DomainFixtures.emailDraft(readyDocument);
        Instant approvedAt = Instant.now();

        email.approve(approvedAt, DomainFixtures.FIXTURE_OWNER_ID);
        assertThat(email.getApprovedAt()).isEqualTo(approvedAt);
        assertThatThrownBy(() -> email.edit(null, "late edit")).isInstanceOf(InvalidStateTransitionException.class);

        email.startSending();
        email.markDeliveryFailed("SMTP down");
        assertThat(email.getStatus()).isEqualTo(CommunicationStatus.FAILED);
        assertThat(email.getFailureReason()).isEqualTo("SMTP down");

        email.startSending(); // retry
        email.markSent("team@docpilot.com", "msg-1", Instant.now());

        assertThat(email.getStatus()).isEqualTo(CommunicationStatus.SENT);
        assertThat(email.getDeliveryAttempts()).isEqualTo(2);
        assertThat(email.getFailureReason()).isNull();
        assertThat(email.getExternalId()).isEqualTo("msg-1");
    }

    @Test
    void approvingTwiceOrAfterRejectionFails() {
        Communication approved = DomainFixtures.approved(DomainFixtures.emailDraft(readyDocument));
        assertThatThrownBy(() -> approved.approve(Instant.now(), DomainFixtures.FIXTURE_OWNER_ID)).hasMessageContaining("already been approved");

        Communication rejected = DomainFixtures.emailDraft(readyDocument);
        rejected.reject();
        assertThatThrownBy(() -> rejected.approve(Instant.now(), DomainFixtures.FIXTURE_OWNER_ID)).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(rejected::reject).hasMessageContaining("already been rejected");
    }

    @Test
    void cannotSendWithoutApproval() {
        Communication draft = DomainFixtures.emailDraft(readyDocument);
        assertThatThrownBy(draft::startSending).isInstanceOf(InvalidStateTransitionException.class);
        assertThatThrownBy(() -> draft.markSent("x", "y", Instant.now())).isInstanceOf(InvalidStateTransitionException.class);
    }

    @ParameterizedTest
    @EnumSource(CommunicationStatus.class)
    void terminalStatesAllowNoTransitions(CommunicationStatus from) {
        if (from.isTerminal()) {
            for (CommunicationStatus to : CommunicationStatus.values()) {
                assertThat(from.canTransitionTo(to)).isFalse();
            }
        }
    }

    @Test
    void approvalRecordsTheApprover() {
        Communication draft = DomainFixtures.emailDraft(DomainFixtures.readyDocument());
        UUID approver = UUID.randomUUID();
        draft.approve(Instant.now(), approver);
        assertThat(draft.getApprovedBy()).isEqualTo(approver);
        assertThatThrownBy(() -> DomainFixtures.socialDraft(DomainFixtures.readyDocument()).approve(Instant.now(), null))
                .isInstanceOf(NullPointerException.class);
    }
}
