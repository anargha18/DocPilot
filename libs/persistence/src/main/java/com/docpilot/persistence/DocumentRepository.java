package com.docpilot.persistence;

import com.docpilot.domain.Document;
import com.docpilot.domain.DocumentStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DocumentRepository extends JpaRepository<Document, UUID> {
    List<Document> findByStatus(DocumentStatus status);
    List<Document> findAllByOrderByCreatedAtDesc();

    /** Owner-scoped lookups: a document of another user is indistinguishable from a missing one (404, F-11). */
    Optional<Document> findByIdAndOwnerId(UUID id, UUID ownerId);
    boolean existsByIdAndOwnerId(UUID id, UUID ownerId);
    Page<Document> findByOwnerId(UUID ownerId, Pageable pageable);
}
