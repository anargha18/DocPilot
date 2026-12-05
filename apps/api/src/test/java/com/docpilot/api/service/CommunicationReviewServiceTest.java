package com.docpilot.api.service;

import com.docpilot.persistence.audit.AuditTrail;
import com.docpilot.domain.AuditAction;
import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import com.docpilot.domain.InvalidStateTransitionException;
import com.docpilot.domain.NotFoundException;
import com.docpilot.messaging.event.CommunicationApprovedEvent;
import com.docpilot.observability.PipelineObservations;
import com.docpilot.messaging.outbox.OutboxWriter;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.domain.testsupport.DomainFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CommunicationReviewServiceTest {

    @Mock
    private CommunicationRepository communicationRepository;

    @Mock
    private AuditTrail auditTrail;

    @Mock
    private OutboxWriter outboxWriter;


    private CommunicationReviewService reviewService;
    private Document document;

    @BeforeEach
    void setUp() {
        lenient().when(communicationRepository.save(any(Communication.class))).thenAnswer(i -> i.getArgument(0));
        reviewService = new CommunicationReviewService(communicationRepository, auditTrail, outboxWriter,
                PipelineObservations.noop());
        document = DomainFixtures.withId(DomainFixtures.readyDocument("memo.txt"));
    }

    private Communication stored(Communication communication) {
        DomainFixtures.withId(communication);
        when(communicationRepository.findByIdAndOwner(communication.getId(), DomainFixtures.FIXTURE_OWNER_ID)).thenReturn(Optional.of(communication));
        return communication;
    }

    @Test
    @DisplayName("editCommunication rejects a null id, blank content and unknown communications")
    void editCommunication_Validation() {
        assertThatThrownBy(() -> reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, null, "content"))
                .isInstanceOf(IllegalArgumentException.class);

        Communication comm = stored(DomainFixtures.emailDraft(document));
        assertThatThrownBy(() -> reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "   "))
                .isInstanceOf(IllegalArgumentException.class);

        UUID unknown = UUID.randomUUID();
        when(communicationRepository.findByIdAndOwner(unknown, DomainFixtures.FIXTURE_OWNER_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, unknown, "content"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    @DisplayName("editCommunication enforces exactly one edit round")
    void editCommunication_EnforcesSingleEditRound() {
        Communication comm = stored(DomainFixtures.emailDraft(document));
        reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "First edit");

        assertThatThrownBy(() -> reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "Second edit attempt"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Only exactly one edit round is permitted");
    }

    @Test
    @DisplayName("editCommunication enforces the 280-character limit for social media posts")
    void editCommunication_EnforcesSocialMediaCharacterLimit() {
        Communication comm = stored(DomainFixtures.socialDraft(document));

        assertThatThrownBy(() -> reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "A".repeat(281)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("exceeds the maximum limit of 280 characters");
        verify(communicationRepository, never()).save(any());
    }

    @Test
    @DisplayName("editCommunication stores a revision, keeps DRAFT and audits; a Subject: line becomes the subject")
    void editCommunication_ValidEdit_Success() {
        Communication comm = stored(DomainFixtures.emailDraft(document));

        Communication updated = reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "Subject: Revised subject\n\nRevised body");

        assertThat(updated.getStatus()).isEqualTo(CommunicationStatus.DRAFT);
        assertThat(updated.getSubject()).isEqualTo("Revised subject");
        assertThat(updated.getBody()).isEqualTo("Revised body");
        assertThat(updated.getEditCount()).isEqualTo(1);
        assertThat(updated.getRevisions()).hasSize(2);
        verify(auditTrail).communication(eq(updated), eq(AuditAction.COMMUNICATION_EDITED), anyString(), anyMap());
    }

    @Test
    @DisplayName("editCommunication with an explicit subject uses it")
    void editCommunication_ExplicitSubject() {
        Communication comm = stored(DomainFixtures.emailDraft(document));

        Communication updated = reviewService.editCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId(), "New subject", "New body");

        assertThat(updated.getSubject()).isEqualTo("New subject");
        assertThat(updated.getBody()).isEqualTo("New body");
    }

    @Test
    @DisplayName("approveCommunication approves a draft, audits, and writes content.approved with subject and body")
    @SuppressWarnings("unchecked")
    void approveCommunication_Success() {
        Communication comm = stored(DomainFixtures.emailDraft(document));

        Communication approved = reviewService.approveCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId());

        assertThat(approved.getStatus()).isEqualTo(CommunicationStatus.APPROVED);
        assertThat(approved.getApprovedAt()).isNotNull();
        assertThat(approved.getApprovedBy()).isEqualTo(DomainFixtures.FIXTURE_OWNER_ID);
        assertThat(document.getStatus()).as("approval never changes the document").isEqualTo(DocumentStatus.READY);
        verify(auditTrail).communication(eq(approved), eq(AuditAction.COMMUNICATION_APPROVED), anyString(), anyMap());

        ArgumentCaptor<Function<UUID, Object>> payload = ArgumentCaptor.forClass(Function.class);
        verify(outboxWriter).append(eq("COMMUNICATION"), eq(comm.getId().toString()), eq("communication.approved"),
                payload.capture(), any());
        CommunicationApprovedEvent event = (CommunicationApprovedEvent) payload.getValue().apply(UUID.randomUUID());
        assertThat(event.getSubject()).isEqualTo("Quarterly update");
        assertThat(event.getApprovedContent()).isEqualTo(comm.getBody());
        assertThat(event.getType()).isEqualTo(CommunicationType.EMAIL);
    }

    @Test
    @DisplayName("approveCommunication rejects an already approved communication")
    void approveCommunication_AlreadyApproved_ThrowsException() {
        Communication comm = stored(DomainFixtures.approved(DomainFixtures.emailDraft(document)));

        assertThatThrownBy(() -> reviewService.approveCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has already been approved");
        verifyNoInteractions(outboxWriter);
    }

    @Test
    @DisplayName("rejectCommunication marks the draft REJECTED, audits, emits nothing and leaves the document alone")
    void rejectCommunication_Success() {
        Communication comm = stored(DomainFixtures.socialDraft(document));

        Communication rejected = reviewService.rejectCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId());

        assertThat(rejected.getStatus()).isEqualTo(CommunicationStatus.REJECTED);
        assertThat(document.getStatus()).isEqualTo(DocumentStatus.READY);
        verify(auditTrail).communication(eq(rejected), eq(AuditAction.COMMUNICATION_REJECTED), anyString(), anyMap());
        verifyNoInteractions(outboxWriter);
    }

    @Test
    @DisplayName("rejectCommunication refuses an approved communication")
    void rejectCommunication_Approved_Throws() {
        Communication comm = stored(DomainFixtures.approved(DomainFixtures.emailDraft(document)));

        assertThatThrownBy(() -> reviewService.rejectCommunication(DomainFixtures.FIXTURE_OWNER_ID, comm.getId()))
                .isInstanceOf(InvalidStateTransitionException.class);
    }
}
