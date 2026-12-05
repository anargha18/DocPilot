package com.docpilot.api.service;

import com.docpilot.domain.Communication;
import com.docpilot.domain.CommunicationRevision;
import com.docpilot.domain.NotFoundException;
import com.docpilot.persistence.CommunicationRepository;
import com.docpilot.persistence.CommunicationRevisionRepository;
import com.docpilot.persistence.DocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Read side for communications (controllers no longer use repositories directly, F-18). Scoped to the owner of the
 * document: other users' communications are not found (F-11).
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommunicationQueryService {

    private final CommunicationRepository communicationRepository;
    private final CommunicationRevisionRepository revisionRepository;
    private final DocumentRepository documentRepository;

    public Communication get(UUID ownerId, UUID communicationId) {
        return communicationRepository.findByIdAndOwner(communicationId, ownerId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
    }

    public List<Communication> listForDocument(UUID ownerId, UUID documentId) {
        if (!documentRepository.existsByIdAndOwnerId(documentId, ownerId)) {
            throw new NotFoundException("Document", documentId);
        }
        return communicationRepository.findByDocument_IdOrderByCreatedAtAsc(documentId);
    }

    public List<CommunicationRevision> revisions(UUID ownerId, UUID communicationId) {
        get(ownerId, communicationId);
        return revisionRepository.findByCommunicationIdOrderByRevisionNumberAsc(communicationId);
    }
}
