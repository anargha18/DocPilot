package com.docpilot.common.repository;

import com.docpilot.common.AbstractPostgresRepositoryTest;
import com.docpilot.common.audit.AuditTrail;
import com.docpilot.common.domain.AuditAction;
import com.docpilot.common.domain.AuditEntityType;
import com.docpilot.common.domain.AuditEvent;
import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.Document;
import com.docpilot.common.testsupport.DomainFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Transactional
class AuditEventRepositoryTest extends AbstractPostgresRepositoryTest {

    @Autowired
    private DocumentRepository documentRepository;

    @Autowired
    private CommunicationRepository communicationRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private AuditTrail auditTrail;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("AuditTrail writes ordered events for a document and its communications with JSON payloads")
    void shouldRecordOrderedTrail() {
        Document document = documentRepository.save(DomainFixtures.readyDocument());
        Communication communication = communicationRepository.save(DomainFixtures.emailDraft(document));

        auditTrail.document(document, AuditAction.DOCUMENT_UPLOADED, "uploaded", Map.of("fileSize", 128));
        auditTrail.communication(communication, AuditAction.COMMUNICATION_GENERATED, "generated", Map.of("type", "EMAIL"));
        auditTrail.communication(communication, AuditAction.COMMUNICATION_APPROVED, "approved", null);

        List<AuditEvent> trail = auditEventRepository.findByDocumentIdOrderByIdAsc(document.getId());
        assertThat(trail).extracting(AuditEvent::getAction).containsExactly(AuditAction.DOCUMENT_UPLOADED,
                AuditAction.COMMUNICATION_GENERATED, AuditAction.COMMUNICATION_APPROVED);
        assertThat(trail.get(1).getEntityType()).isEqualTo(AuditEntityType.COMMUNICATION);
        assertThat(trail.get(1).getEntityId()).isEqualTo(communication.getId());
        assertThat(trail.get(0).getActor()).isEqualTo(AuditTrail.SYSTEM_ACTOR);
        assertThat(trail.get(0).getPayload()).contains("\"fileSize\"");
        assertThat(trail.get(2).getPayload()).isEqualTo("{}");
        assertThat(auditEventRepository.findByEntityTypeAndEntityIdOrderByIdAsc(AuditEntityType.COMMUNICATION,
                communication.getId())).hasSize(2);
    }

    @Test
    @DisplayName("audit_events is append-only: the database rejects updates")
    void shouldRejectUpdates() {
        Document document = documentRepository.save(DomainFixtures.readyDocument());
        AuditEvent event = auditTrail.document(document, AuditAction.DOCUMENT_UPLOADED, "uploaded", null);
        auditEventRepository.flush();

        assertThatThrownBy(() -> jdbcTemplate.update("UPDATE audit_events SET summary = 'tampered' WHERE id = ?", event.getId()))
                .hasMessageContaining("append-only");
    }
}
