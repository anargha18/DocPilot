package com.docpilot.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * An email or social post generated from a document, with its own lifecycle ({@link CommunicationStatus}).
 * It is created as a request ({@link #request}); the worker fills in the text ({@link #startGeneration},
 * {@link #completeGeneration}). The text is kept as structured {@code subject}/{@code body}; every version is stored
 * as a {@link CommunicationRevision}. All state changes go through the methods below (finding F-15).
 */
@Getter
@Entity
@Table(name = "communications")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Communication extends BaseEntity {

    public static final int SOCIAL_MAX_CHARS = 280;
    /** Business rule: the user may edit a draft exactly once. */
    public static final int MAX_EDITS = 1;

    @Version
    @Column(name = "version")
    private Long version;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false, updatable = false)
    private Document document;

    @Enumerated(EnumType.STRING)
    @Column(name = "type", nullable = false, updatable = false, length = 50)
    private CommunicationType type;

    @Column(name = "subject", length = 998)
    private String subject;

    /** Null until generated. */
    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

    /** Generation instructions captured with the request. */
    @Column(name = "tone", length = 200)
    private String tone;

    @Column(name = "target_platform", length = 100)
    private String targetPlatform;

    @Column(name = "generation_attempts", nullable = false)
    private int generationAttempts;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private CommunicationStatus status;

    @Column(name = "edit_count", nullable = false)
    private int editCount;

    @Column(name = "approved_at")
    private Instant approvedAt;

    /** The user who approved the draft ({@code users.id}); null for approvals recorded before Phase 5. */
    @Column(name = "approved_by")
    private UUID approvedBy;

    @Column(name = "sent_at")
    private Instant sentAt;

    @Column(name = "destination", length = 320)
    private String destination;

    @Column(name = "external_id")
    private String externalId;

    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "delivery_attempts", nullable = false)
    private int deliveryAttempts;

    @Column(name = "correlation_id")
    private String correlationId;

    /** Provenance of the generated text (Phase 7, F-19). */
    @Column(name = "model", length = 100)
    private String model;

    @Column(name = "prompt_version", length = 120)
    private String promptVersion;

    /** JSON array of the generated revision's citations ({@code sourceId, chunkIndex, quote, verified}). */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "citations", columnDefinition = "jsonb", nullable = false)
    private String citationsJson = "[]";

    /** True when the delivery went to a simulator instead of the real provider (F-20). */
    @Column(name = "delivery_simulated", nullable = false)
    private boolean deliverySimulated;

    @OneToMany(mappedBy = "communication", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("revisionNumber ASC")
    private List<CommunicationRevision> revisions = new ArrayList<>();

    /** A request to generate a communication for a READY document; the worker generates the text. */
    public static Communication request(Document document, CommunicationType type, String tone, String targetPlatform,
                                        String correlationId) {
        Objects.requireNonNull(document, "document");
        Objects.requireNonNull(type, "type");
        document.requireReady();

        Communication communication = new Communication();
        communication.document = document;
        communication.type = type;
        communication.status = CommunicationStatus.REQUESTED;
        communication.tone = blankToNull(tone);
        communication.targetPlatform = blankToNull(targetPlatform);
        communication.correlationId = correlationId;
        return communication;
    }

    /** A generated draft in one step (requested, generated, completed); used by tests and tools. */
    public static Communication draft(Document document, CommunicationType type, String subject, String body,
                                      String correlationId) {
        Communication communication = request(document, type, null, null, correlationId);
        communication.startGeneration();
        communication.completeGeneration(subject, body);
        return communication;
    }

    /** The worker starts (or, after a redelivery or failure, restarts) generating the text. */
    public void startGeneration() {
        transitionTo(CommunicationStatus.GENERATING);
        this.generationAttempts++;
        this.failureReason = null;
    }

    /** The generated text arrived: becomes a DRAFT with revision 1. */
    public void completeGeneration(String generatedSubject, String generatedBody) {
        completeGeneration(generatedSubject, generatedBody, null, null, "[]");
    }

    /**
     * The generated text arrived with its provenance: becomes a DRAFT with revision 1.
     *
     * @param citationsJson JSON array of citations for the generated text ({@code null} = none)
     */
    public void completeGeneration(String generatedSubject, String generatedBody, String generatedBy,
                                   String generatedWithPrompt, String citationsJson) {
        if (status != CommunicationStatus.GENERATING) {
            throw InvalidStateTransitionException.of("Communication", getId(), status, CommunicationStatus.DRAFT);
        }
        applyContent(generatedSubject, generatedBody, RevisionSource.GENERATED);
        this.model = generatedBy;
        this.promptVersion = generatedWithPrompt;
        this.citationsJson = citationsJson != null ? citationsJson : "[]";
        this.status = CommunicationStatus.DRAFT;
    }

    public void markGenerationFailed(String reason) {
        transitionTo(CommunicationStatus.GENERATION_FAILED);
        this.failureReason = reason;
    }

    /** The user asks again after generation failed for good (retries exhausted). */
    public void retryGeneration() {
        transitionTo(CommunicationStatus.REQUESTED);
        this.failureReason = null;
    }

    /**
     * The user's single edit of a draft. For email, a {@code null} subject keeps the current one;
     * social posts have no subject and must fit {@value #SOCIAL_MAX_CHARS} characters.
     */
    public void edit(String newSubject, String newBody) {
        if (status != CommunicationStatus.DRAFT) {
            throw new InvalidStateTransitionException("Cannot edit communication [" + getId() + "] in status "
                    + status + ". Only DRAFT communications can be edited.");
        }
        if (editCount >= MAX_EDITS) {
            throw new InvalidStateTransitionException("Communication [" + getId()
                    + "] has already been edited once. Only exactly one edit round is permitted.");
        }
        String effectiveSubject = newSubject != null && !newSubject.isBlank() ? newSubject : subject;
        applyContent(effectiveSubject, newBody, RevisionSource.USER_EDIT);
        editCount++;
    }

    public void approve(Instant when, UUID approver) {
        Objects.requireNonNull(approver, "approver");
        if (status == CommunicationStatus.APPROVED) {
            throw new InvalidStateTransitionException("Communication [" + getId() + "] has already been approved.");
        }
        transitionTo(CommunicationStatus.APPROVED);
        this.approvedAt = when;
        this.approvedBy = approver;
    }

    public void reject() {
        if (status == CommunicationStatus.REJECTED) {
            throw new InvalidStateTransitionException("Communication [" + getId() + "] has already been rejected.");
        }
        transitionTo(CommunicationStatus.REJECTED);
    }

    /** Claims the communication for an external send (APPROVED, or FAILED for a retry). */
    public void startSending() {
        transitionTo(CommunicationStatus.SENDING);
        this.deliveryAttempts++;
        this.failureReason = null;
    }

    public void markSent(String destination, String externalId, Instant when) {
        markSent(destination, externalId, false, when);
    }

    /** @param simulated the provider was a simulator: nothing reached the real platform (F-20) */
    public void markSent(String destination, String externalId, boolean simulated, Instant when) {
        transitionTo(CommunicationStatus.SENT);
        this.destination = destination;
        this.externalId = externalId;
        this.deliverySimulated = simulated;
        this.sentAt = when;
        this.failureReason = null;
    }

    public void markDeliveryFailed(String reason) {
        transitionTo(CommunicationStatus.FAILED);
        this.failureReason = reason;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    public UUID getDocumentId() {
        return document.getId();
    }

    public List<CommunicationRevision> getRevisions() {
        return Collections.unmodifiableList(revisions);
    }

    private void applyContent(String newSubject, String newBody, RevisionSource source) {
        if (newBody == null || newBody.isBlank()) {
            throw new IllegalArgumentException("Communication body must not be blank");
        }
        String trimmedBody = newBody.trim();
        String trimmedSubject = null;
        if (type == CommunicationType.SOCIAL) {
            if (trimmedBody.length() > SOCIAL_MAX_CHARS) {
                throw new IllegalArgumentException("Social media post content exceeds the maximum limit of "
                        + SOCIAL_MAX_CHARS + " characters (length: " + trimmedBody.length() + ")");
            }
        } else if (newSubject != null && !newSubject.isBlank()) {
            trimmedSubject = newSubject.trim();
        }
        this.subject = trimmedSubject;
        this.body = trimmedBody;
        revisions.add(new CommunicationRevision(this, revisions.size() + 1, source, trimmedSubject, trimmedBody));
    }

    private void transitionTo(CommunicationStatus target) {
        if (!status.canTransitionTo(target)) {
            throw InvalidStateTransitionException.of("Communication", getId(), status, target);
        }
        this.status = target;
    }

    @Override
    public String toString() {
        return "Communication[" + getId() + ", " + type + ", " + status + "]";
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof Communication other && getId() != null && Objects.equals(getId(), other.getId()));
    }

    @Override
    public int hashCode() {
        return Communication.class.hashCode();
    }
}
