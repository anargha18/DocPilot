package com.docpilot.api.service;

import com.docpilot.api.dto.DocumentAnalysisResponse;
import com.docpilot.domain.NotFoundException;
import com.docpilot.persistence.DocumentAnalysisRepository;
import com.docpilot.persistence.DocumentRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/** Reads a document's AI analysis for its owner (Phase 6: shown in the document view). */
@Service
public class DocumentAnalysisQueryService {

    private final DocumentRepository documentRepository;
    private final DocumentAnalysisRepository analysisRepository;
    private final ObjectMapper objectMapper;

    public DocumentAnalysisQueryService(DocumentRepository documentRepository,
                                        DocumentAnalysisRepository analysisRepository,
                                        ObjectMapper objectMapper) {
        this.documentRepository = documentRepository;
        this.analysisRepository = analysisRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * The analysis of the caller's document. 404 if the document does not exist or belongs to someone else, and
     * also while it is not analysed yet (clients ask only once the document is {@code READY}).
     */
    @Transactional(readOnly = true)
    public DocumentAnalysisResponse getAnalysis(UUID ownerId, UUID documentId) {
        if (!documentRepository.existsByIdAndOwnerId(documentId, ownerId)) {
            throw new NotFoundException("Document", documentId);
        }
        return analysisRepository.findByDocumentId(documentId)
                .map(analysis -> DocumentAnalysisResponse.from(analysis, objectMapper))
                .orElseThrow(() -> new NotFoundException("Analysis of document", documentId));
    }
}
