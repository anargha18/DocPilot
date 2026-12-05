package com.docpilot.persistence;

import com.docpilot.domain.AuditEntityType;
import com.docpilot.domain.AuditEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface AuditEventRepository extends JpaRepository<AuditEvent, Long> {
    /** Chronological trail of a document and its communications. */
    List<AuditEvent> findByDocumentIdOrderByIdAsc(UUID documentId);

    List<AuditEvent> findByEntityTypeAndEntityIdOrderByIdAsc(AuditEntityType entityType, UUID entityId);
}
