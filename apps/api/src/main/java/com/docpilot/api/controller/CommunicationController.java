package com.docpilot.api.controller;

import com.docpilot.api.dto.CommunicationResponse;
import com.docpilot.api.dto.CommunicationRevisionResponse;
import com.docpilot.api.dto.CreateCommunicationRequest;
import com.docpilot.api.dto.EditCommunicationRequest;
import com.docpilot.api.security.AuthenticatedUser;
import com.docpilot.domain.Communication;
import com.docpilot.api.service.CommunicationQueryService;
import com.docpilot.api.service.CommunicationRequestService;
import com.docpilot.api.service.CommunicationReviewService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
@Tag(name = "Communications", description = "Asynchronous generation, single edit, approval and delivery status. "
        + "Only the owner of the document sees its communications (others get 404).")
@SecurityRequirement(name = "BearerAuth")
public class CommunicationController {

    private final CommunicationRequestService communicationRequestService;
    private final CommunicationReviewService communicationReviewService;
    private final CommunicationQueryService communicationQueryService;

    @Operation(summary = "Request a communication",
            description = "Queues generation of an EMAIL or SOCIAL draft and returns immediately (202, status "
                    + "REQUESTED). The worker generates the text; follow progress via GET /communications/{id} or "
                    + "the document's event stream.")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Requested"),
            @ApiResponse(responseCode = "400", description = "Invalid request"),
            @ApiResponse(responseCode = "404", description = "Document not found"),
            @ApiResponse(responseCode = "409", description = "Document is not READY")
    })
    @PostMapping("/documents/{id}/communications")
    public ResponseEntity<CommunicationResponse> requestCommunication(AuthenticatedUser user,
                                                                      @PathVariable("id") UUID documentId,
                                                                      @Valid @RequestBody CreateCommunicationRequest request) {
        Communication comm = communicationRequestService.request(user.id(), documentId, request.getType(),
                request.getTone(), request.getTargetPlatform());
        return ResponseEntity.accepted()
                .location(ServletUriComponentsBuilder.fromCurrentContextPath()
                        .path("/api/v1/communications/{id}").buildAndExpand(comm.getId()).toUri())
                .body(CommunicationResponse.from(comm));
    }

    @Operation(summary = "List the communications of a document")
    @GetMapping("/documents/{id}/communications")
    public List<CommunicationResponse> getCommunicationsForDocument(AuthenticatedUser user,
                                                                    @PathVariable("id") UUID documentId) {
        return communicationQueryService.listForDocument(user.id(), documentId).stream().map(CommunicationResponse::from).toList();
    }

    @Operation(summary = "Get a communication")
    @GetMapping("/communications/{id}")
    public CommunicationResponse getCommunication(AuthenticatedUser user, @PathVariable("id") UUID id) {
        return CommunicationResponse.from(communicationQueryService.get(user.id(), id));
    }

    @Operation(summary = "List revisions", description = "Revision 1 is generated, revision 2 the user's single edit.")
    @GetMapping("/communications/{id}/revisions")
    public List<CommunicationRevisionResponse> getRevisions(AuthenticatedUser user, @PathVariable("id") UUID id) {
        return communicationQueryService.revisions(user.id(), id).stream().map(CommunicationRevisionResponse::from).toList();
    }

    @Operation(summary = "Retry generation", description = "Only after generation failed for good (GENERATION_FAILED).")
    @ApiResponses({
            @ApiResponse(responseCode = "202", description = "Requested again"),
            @ApiResponse(responseCode = "409", description = "Not in GENERATION_FAILED")
    })
    @PostMapping("/communications/{id}/retry")
    public ResponseEntity<CommunicationResponse> retryGeneration(AuthenticatedUser user, @PathVariable("id") UUID id) {
        return ResponseEntity.accepted().body(CommunicationResponse.from(communicationRequestService.retry(user.id(), id)));
    }

    @Operation(summary = "Edit a draft (once)")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Edited"),
            @ApiResponse(responseCode = "400", description = "Blank or over the 280-character social limit"),
            @ApiResponse(responseCode = "409", description = "Already edited, or not a DRAFT")
    })
    @PatchMapping("/communications/{id}")
    public CommunicationResponse editCommunication(AuthenticatedUser user, @PathVariable("id") UUID id,
                                                   @RequestBody(required = false) EditCommunicationRequest request) {
        String subject = request != null ? request.getSubject() : null;
        String body = request != null ? request.getBody() : null;
        return CommunicationResponse.from(communicationReviewService.editCommunication(user.id(), id, subject, body));
    }

    @Operation(summary = "Approve a draft", description = "Queues delivery (communication.approved).")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Approved"),
            @ApiResponse(responseCode = "409", description = "Not a DRAFT")
    })
    @PostMapping("/communications/{id}/approve")
    public CommunicationResponse approveCommunication(AuthenticatedUser user, @PathVariable("id") UUID id) {
        return CommunicationResponse.from(communicationReviewService.approveCommunication(user.id(), id));
    }

    @Operation(summary = "Reject a draft")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Rejected"),
            @ApiResponse(responseCode = "409", description = "Not a DRAFT")
    })
    @PostMapping("/communications/{id}/reject")
    public CommunicationResponse rejectCommunication(AuthenticatedUser user, @PathVariable("id") UUID id) {
        return CommunicationResponse.from(communicationReviewService.rejectCommunication(user.id(), id));
    }
}
