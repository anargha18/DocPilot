package com.docpilot.common.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/** One version of a communication's text: revision 1 is generated, revision 2 the user's single edit. */
@Getter
@Entity
@Immutable
@Table(name = "communication_revisions")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CommunicationRevision {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "communication_id", nullable = false, updatable = false)
    private Communication communication;

    @Column(name = "revision_number", nullable = false, updatable = false)
    private int revisionNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, updatable = false, length = 20)
    private RevisionSource source;

    @Column(name = "subject", updatable = false, length = 998)
    private String subject;

    @Column(name = "body", nullable = false, updatable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    CommunicationRevision(Communication communication, int revisionNumber, RevisionSource source,
                          String subject, String body) {
        this.communication = communication;
        this.revisionNumber = revisionNumber;
        this.source = source;
        this.subject = subject;
        this.body = body;
        this.createdAt = Instant.now();
    }
}
