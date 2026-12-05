package com.docpilot.common.domain;

import com.docpilot.common.testsupport.DomainFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.time.Instant;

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

        email.approve(approvedAt);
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
        assertThatThrownBy(() -> approved.approve(Instant.now())).hasMessageContaining("already been approved");

        Communication rejected = DomainFixtures.emailDraft(readyDocument);
        rejected.reject();
        assertThatThrownBy(() -> rejected.approve(Instant.now())).isInstanceOf(InvalidStateTransitionException.class);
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
}
