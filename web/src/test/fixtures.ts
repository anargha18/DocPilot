import type {
  AuditEvent,
  AuthResponse,
  CommunicationResponse,
  DocumentAnalysis,
  DocumentPage,
  DocumentResponse,
  UserResponse,
} from '../api/types'
import { toSession, type Session } from '../api/session'

export const DOCUMENT_ID = '11111111-1111-4111-8111-111111111111'
export const EMAIL_ID = '22222222-2222-4222-8222-222222222222'

export function user(overrides: Partial<UserResponse> = {}): UserResponse {
  return {
    id: '00000000-0000-4000-8000-0000000000aa',
    email: 'ada@example.com',
    displayName: 'Ada',
    role: 'USER',
    roles: ['USER'],
    createdAt: '2026-12-01T10:00:00Z',
    ...overrides,
  }
}

export function authResponse(token = 'access-1', overrides: Partial<UserResponse> = {}): AuthResponse {
  return { accessToken: token, tokenType: 'Bearer', expiresIn: 900, user: user(overrides) }
}

export function session(token = 'access-1', overrides: Partial<UserResponse> = {}): Session {
  return toSession(authResponse(token, overrides))
}

export function document(overrides: Partial<DocumentResponse> = {}): DocumentResponse {
  return {
    id: DOCUMENT_ID,
    filename: 'launch-plan.pdf',
    contentType: 'application/pdf',
    fileSize: 48_213,
    checksumSha256: 'abc',
    status: 'READY',
    failureReason: null,
    correlationId: 'corr-1',
    createdAt: '2026-12-05T09:00:00Z',
    updatedAt: '2026-12-05T09:01:00Z',
    ...overrides,
  }
}

export function page(items: DocumentResponse[]): DocumentPage {
  return { items, page: 0, size: 20, totalElements: items.length, totalPages: items.length ? 1 : 0 }
}

export function analysis(overrides: Partial<DocumentAnalysis> = {}): DocumentAnalysis {
  return {
    summary: 'DocPilot 1.0 launches on 1 March with live status updates.',
    category: 'Product announcement',
    keyFacts: ['Launch on 1 March', 'Available to all customers'],
    analyzedAt: '2026-12-05T09:01:00Z',
    provenance: {
      model: 'docpilot-mock',
      promptVersion: 'analysis.v1@8c541eac65f4',
      strategy: 'SINGLE_PASS',
      sectionCount: 1,
      tokensIn: 1200,
      tokensOut: 180,
      latencyMs: 900,
      costUsd: 0,
    },
    ...overrides,
  }
}

export function communication(overrides: Partial<CommunicationResponse> = {}): CommunicationResponse {
  return {
    id: EMAIL_ID,
    documentId: DOCUMENT_ID,
    type: 'EMAIL',
    subject: 'DocPilot 1.0 is here',
    body: 'Hello team,\n\nDocPilot 1.0 launches on 1 March.',
    status: 'DRAFT',
    editCount: 0,
    deliveryAttempts: 0,
    destination: null,
    externalId: null,
    failureReason: null,
    approvedAt: null,
    approvedBy: null,
    sentAt: null,
    deliverySimulated: false,
    model: 'docpilot-mock',
    promptVersion: 'email.v1@df799fa326dd',
    citations: [],
    correlationId: 'corr-2',
    createdAt: '2026-12-05T09:02:00Z',
    updatedAt: '2026-12-05T09:02:30Z',
    ...overrides,
  }
}

export function auditEvent(overrides: Partial<AuditEvent> = {}): AuditEvent {
  return {
    id: 1,
    documentId: DOCUMENT_ID,
    entityType: 'DOCUMENT',
    entityId: DOCUMENT_ID,
    action: 'DOCUMENT_UPLOADED',
    actor: 'ada@example.com',
    summary: null,
    details: {},
    occurredAt: '2026-12-05T09:00:00Z',
    ...overrides,
  }
}
