package com.docpilot.common.service;

import com.docpilot.common.domain.Communication;
import com.docpilot.common.domain.CommunicationRevision;
import com.docpilot.common.domain.NotFoundException;
import com.docpilot.common.repository.CommunicationRepository;
import com.docpilot.common.repository.CommunicationRevisionRepository;
import com.docpilot.common.repository.DocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/** Read side for communications (controllers no longer use repositories directly, F-18). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommunicationQueryService {

    private final CommunicationRepository communicationRepository;
    private final CommunicationRevisionRepository revisionRepository;
    private final DocumentRepository documentRepository;

    public Communication get(UUID communicationId) {
        return communicationRepository.findById(communicationId)
                .orElseThrow(() -> new NotFoundException("Communication", communicationId));
    }

    public List<Communication> listForDocument(UUID documentId) {
        if (!documentRepository.existsById(documentId)) {
            throw new NotFoundException("Document", documentId);
        }
        return communicationRepository.findByDocument_IdOrderByCreatedAtAsc(documentId);
    }

    public List<CommunicationRevision> revisions(UUID communicationId) {
        if (!communicationRepository.existsById(communicationId)) {
            throw new NotFoundException("Communication", communicationId);
        }
        return revisionRepository.findByCommunicationIdOrderByRevisionNumberAsc(communicationId);
    }
}
