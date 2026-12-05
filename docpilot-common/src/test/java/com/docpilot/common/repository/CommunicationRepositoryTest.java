package com.docpilot.common.repository;

import com.docpilot.common.AbstractPostgresRepositoryTest;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationRevision;
import com.docpilot.common.domain.CommunicationStatus;
import com.docpilot.common.domain.CommunicationType;
import com.docpilot.common.domain.Document;
import com.docpilot.common.domain.RevisionSource;
import com.docpilot.common.testsupport.DomainFixtures;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
class CommunicationRepositoryTest extends AbstractPostgresRepositoryTest {

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private CommunicationRevisionRepository revisionRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    @DisplayName("Should persist communications with revisions through the review and delivery workflow")
    void shouldPersistAndSupportWorkflow() {
        Document doc = documentRepository.save(DomainFixtures.readyDocument("product-launch.pdf"));

        Communication emailComm = communicationRepository.save(Communication.draft(doc, CommunicationType.EMAIL,
                "Launch Announcement", "We are excited to unveil...", "corr-1"));
        Communication socialComm = communicationRepository.save(Communication.draft(doc, CommunicationType.SOCIAL,
                null, "Big news! DocPilot is officially live 🚀 #AI #Productivity", "corr-1"));

        assertThat(communicationRepository.findByDocument_IdOrderByCreatedAtAsc(doc.getId())).hasSize(2);
        List<Communication> emailOnly = communicationRepository.findByDocument_IdAndType(doc.getId(), CommunicationType.EMAIL);
        assertThat(emailOnly).extracting(Communication::getId).containsExactly(emailComm.getId());

        // Review and delivery workflow: DRAFT (edited once) -> APPROVED -> SENDING -> SENT
        emailComm.edit("Exclusive Launch Announcement", "We are thrilled to unveil...");
        emailComm.approve(Instant.now());
        emailComm.startSending();
        emailComm.markSent("team@docpilot.com", "msg-42", Instant.now());
        communicationRepository.saveAndFlush(emailComm);
        entityManager.clear();

        Communication reloaded = communicationRepository.findByIdWithDocument(emailComm.getId()).orElseThrow();
        assertThat(reloaded.getStatus()).isEqualTo(CommunicationStatus.SENT);
        assertThat(reloaded.getSubject()).isEqualTo("Exclusive Launch Announcement");
        assertThat(reloaded.getEditCount()).isEqualTo(1);
        assertThat(reloaded.getDeliveryAttempts()).isEqualTo(1);
        assertThat(reloaded.getExternalId()).isEqualTo("msg-42");
        assertThat(reloaded.getApprovedAt()).isNotNull();
        assertThat(reloaded.getSentAt()).isNotNull();

        List<CommunicationRevision> revisions = revisionRepository.findByCommunicationIdOrderByRevisionNumberAsc(emailComm.getId());
        assertThat(revisions).extracting(CommunicationRevision::getSource)
                .containsExactly(RevisionSource.GENERATED, RevisionSource.USER_EDIT);
        assertThat(revisions.get(0).getSubject()).isEqualTo("Launch Announcement");
        assertThat(revisions.get(1).getBody()).isEqualTo("We are thrilled to unveil...");

        assertThat(communicationRepository.findByStatus(CommunicationStatus.SENT)).extracting(Communication::getId)
                .contains(emailComm.getId()).doesNotContain(socialComm.getId());
    }
}
