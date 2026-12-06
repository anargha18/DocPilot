package com.docpilot.persistence;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationStatus;
import com.docpilot.domain.CommunicationType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface CommunicationRepository extends JpaRepository<Communication, UUID> {
    List<Communication> findByDocument_IdOrderByCreatedAtAsc(UUID documentId);
    List<Communication> findByDocument_IdAndType(UUID documentId, CommunicationType type);
    List<Communication> findByStatus(CommunicationStatus status);

    @Query("SELECT c FROM Communication c JOIN FETCH c.document WHERE c.id = :id")
    Optional<Communication> findByIdWithDocument(@Param("id") UUID id);

    /** A communication of a document owned by the given user (otherwise empty, reported as 404, F-11). */
    @Query("SELECT c FROM Communication c JOIN FETCH c.document d WHERE c.id = :id AND d.ownerId = :ownerId")
    Optional<Communication> findByIdAndOwner(@Param("id") UUID id, @Param("ownerId") UUID ownerId);
}
