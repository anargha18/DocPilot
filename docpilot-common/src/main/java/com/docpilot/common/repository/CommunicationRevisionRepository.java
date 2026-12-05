package com.docpilot.common.repository;

import com.docpilot.common.domain.CommunicationRevision;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface CommunicationRevisionRepository extends JpaRepository<CommunicationRevision, UUID> {
    List<CommunicationRevision> findByCommunicationIdOrderByRevisionNumberAsc(UUID communicationId);
}
