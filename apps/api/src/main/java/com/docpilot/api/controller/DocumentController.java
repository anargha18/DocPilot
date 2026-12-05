package com.docpilot.api.controller;

import com.docpilot.api.dto.AuditEventResponse;
import com.docpilot.api.dto.DocumentResponse;
import com.docpilot.api.dto.PageResponse;
import com.docpilot.api.service.DocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/documents")
@RequiredArgsConstructor
@Tag(name = "Documents", description = "Upload, status, live events and audit history of documents")
@SecurityRequirement(name = "BearerAuth")
public class DocumentController {

    private final DocumentService documentService;

    @Operation(summary = "Upload a document",
            description = "Stores the file (PDF, DOCX, TXT) in object storage and queues it for asynchronous analysis.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Uploaded; status UPLOADED"),
            @ApiResponse(responseCode = "400", description = "Empty file"),
            @ApiResponse(responseCode = "503", description = "Object storage unavailable; nothing was stored")
    })
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentResponse> uploadDocument(@RequestParam("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED).body(documentService.uploadDocument(file));
    }

    @Operation(summary = "List documents", description = "Newest first, paginated (size 1-100, default 20).")
    @GetMapping
    public PageResponse<DocumentResponse> listDocuments(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return documentService.listDocuments(page, size);
    }

    @Operation(summary = "Get a document")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Found"),
            @ApiResponse(responseCode = "404", description = "Not found")
    })
    @GetMapping("/{id}")
    public DocumentResponse getDocument(@Parameter(description = "Document id") @PathVariable("id") UUID id) {
        return documentService.getDocument(id);
    }

    @Operation(summary = "Audit trail of a document",
            description = "Who did what, when, to the document and its communications (oldest first).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Audit events"),
            @ApiResponse(responseCode = "404", description = "Document not found")
    })
    @GetMapping("/{id}/activities")
    public List<AuditEventResponse> getActivityHistory(@PathVariable("id") UUID id) {
        return documentService.getActivityHistory(id);
    }

    @Operation(summary = "Live status events (Server-Sent Events)",
            description = "First event 'snapshot' (document + communications), then one event per status change, "
                    + "named after the Kafka topic (document.analyzed, communication.generated, ...). "
                    + "Heartbeat comments every 15 s.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "text/event-stream"),
            @ApiResponse(responseCode = "404", description = "Document not found")
    })
    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(@PathVariable("id") UUID id) {
        return documentService.subscribe(id);
    }
}
