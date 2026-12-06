import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useEffect, useState } from 'react'
import { api, unwrap } from './http'
import { openDocumentStream, type StreamState } from './sse'
import type {
  CommunicationResponse,
  CreateCommunicationRequest,
  DocumentResponse,
  DocumentStatus,
  EditCommunicationRequest,
  ReplayDlqRequest,
} from './types'

export const PAGE_SIZE = 20

export const keys = {
  documents: ['documents'] as const,
  documentPage: (page: number) => ['documents', 'page', page] as const,
  document: (id: string) => ['documents', id] as const,
  analysis: (id: string) => ['documents', id, 'analysis'] as const,
  communications: (id: string) => ['documents', id, 'communications'] as const,
  activities: (id: string) => ['documents', id, 'activities'] as const,
  revisions: (communicationId: string) => ['communications', communicationId, 'revisions'] as const,
  dlq: (topic: string, max: number) => ['admin', 'dlq', topic, max] as const,
  aiUsage: (days: number) => ['admin', 'ai-usage', days] as const,
}

const IN_PROGRESS: ReadonlySet<DocumentStatus> = new Set(['UPLOADED', 'PROCESSING'])

export function isProcessing(status: DocumentStatus): boolean {
  return IN_PROGRESS.has(status)
}

// ------------------------------------------------------------------------------------------------ documents

export function useDocuments(page: number) {
  return useQuery({
    queryKey: keys.documentPage(page),
    queryFn: () => unwrap(api.GET('/api/v1/documents', { params: { query: { page, size: PAGE_SIZE } } })),
    placeholderData: keepPreviousData,
    // The list has no event stream: poll while something is still being analysed
    refetchInterval: (query) => (query.state.data?.items.some((doc) => isProcessing(doc.status)) ? 3_000 : false),
  })
}

export function useDocument(id: string) {
  return useQuery({
    queryKey: keys.document(id),
    queryFn: () => unwrap(api.GET('/api/v1/documents/{id}', { params: { path: { id } } })),
  })
}

export function useAnalysis(id: string, enabled: boolean) {
  return useQuery({
    queryKey: keys.analysis(id),
    queryFn: () => unwrap(api.GET('/api/v1/documents/{id}/analysis', { params: { path: { id } } })),
    enabled,
  })
}

export function useCommunications(documentId: string) {
  return useQuery({
    queryKey: keys.communications(documentId),
    queryFn: () =>
      unwrap(api.GET('/api/v1/documents/{id}/communications', { params: { path: { id: documentId } } })),
  })
}

export function useActivities(documentId: string) {
  return useQuery({
    queryKey: keys.activities(documentId),
    queryFn: () => unwrap(api.GET('/api/v1/documents/{id}/activities', { params: { path: { id: documentId } } })),
  })
}

export function useRevisions(communicationId: string, enabled: boolean) {
  return useQuery({
    queryKey: keys.revisions(communicationId),
    queryFn: () =>
      unwrap(api.GET('/api/v1/communications/{id}/revisions', { params: { path: { id: communicationId } } })),
    enabled,
  })
}

export function useUploadDocument() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (file: File) => {
      const form = new FormData()
      form.append('file', file)
      return unwrap(
        api.POST('/api/v1/documents', {
          // The generated type describes the multipart field as a string; the browser sends the file
          body: form as unknown as { file: string },
        }),
      )
    },
    onSuccess: () => queryClient.invalidateQueries({ queryKey: keys.documents }),
  })
}

// ------------------------------------------------------------------------------------------- communications

/** Refreshes everything shown about a document after one of its communications changed. */
function useRefreshDocument() {
  const queryClient = useQueryClient()
  return (documentId: string) =>
    Promise.all([
      queryClient.invalidateQueries({ queryKey: keys.communications(documentId) }),
      queryClient.invalidateQueries({ queryKey: keys.activities(documentId) }),
    ])
}

/** Replaces one communication in the document's cached list, so the UI updates before the refetch. */
function useStoreCommunication() {
  const queryClient = useQueryClient()
  return (communication: CommunicationResponse) =>
    queryClient.setQueryData<CommunicationResponse[]>(keys.communications(communication.documentId), (list) =>
      list?.some((c) => c.id === communication.id)
        ? list.map((c) => (c.id === communication.id ? communication : c))
        : [...(list ?? []), communication],
    )
}

export function useRequestDraft(documentId: string) {
  const store = useStoreCommunication()
  const refresh = useRefreshDocument()
  return useMutation({
    mutationFn: (request: CreateCommunicationRequest) =>
      unwrap(
        api.POST('/api/v1/documents/{id}/communications', { params: { path: { id: documentId } }, body: request }),
      ),
    onSuccess: async (communication) => {
      store(communication)
      await refresh(documentId)
    },
  })
}

type CommunicationAction = 'approve' | 'reject' | 'retry'

export function useCommunicationAction(communication: CommunicationResponse, action: CommunicationAction) {
  const store = useStoreCommunication()
  const refresh = useRefreshDocument()
  const path = { params: { path: { id: communication.id } } }
  return useMutation({
    mutationFn: () => {
      switch (action) {
        case 'approve':
          return unwrap(api.POST('/api/v1/communications/{id}/approve', path))
        case 'reject':
          return unwrap(api.POST('/api/v1/communications/{id}/reject', path))
        case 'retry':
          return unwrap(api.POST('/api/v1/communications/{id}/retry', path))
      }
    },
    onSuccess: async (updated) => {
      store(updated)
      await refresh(communication.documentId)
    },
  })
}

export function useEditCommunication(communication: CommunicationResponse) {
  const store = useStoreCommunication()
  const refresh = useRefreshDocument()
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (edit: EditCommunicationRequest) =>
      unwrap(api.PATCH('/api/v1/communications/{id}', { params: { path: { id: communication.id } }, body: edit })),
    onSuccess: async (updated) => {
      store(updated)
      await Promise.all([
        refresh(communication.documentId),
        queryClient.invalidateQueries({ queryKey: keys.revisions(communication.id) }),
      ])
    },
  })
}

// ------------------------------------------------------------------------------------------------ live events

/**
 * Keeps a document's queries current through its event stream: the snapshot seeds the cache, every status change
 * refetches what it affects. Returns the connection state for a "live" indicator.
 */
export function useDocumentEvents(documentId: string): StreamState {
  const queryClient = useQueryClient()
  const [state, setState] = useState<StreamState>('connecting')

  useEffect(() => {
    return openDocumentStream(documentId, {
      onSnapshot: ({ document, communications }) => {
        queryClient.setQueryData<DocumentResponse>(keys.document(documentId), document)
        queryClient.setQueryData<CommunicationResponse[]>(keys.communications(documentId), communications)
      },
      onEvent: (event) => {
        // A document event changes the document, its analysis and the list; a communication event only its
        // document's communications and audit trail
        const affected = event.event.startsWith('document.')
          ? [keys.documents]
          : [keys.communications(documentId), keys.activities(documentId)]
        affected.forEach((queryKey) => void queryClient.invalidateQueries({ queryKey }))
      },
      onState: setState,
    })
  }, [documentId, queryClient])

  return state
}

// ------------------------------------------------------------------------------------------------------ admin

export const DLQ_TOPICS = ['document.uploaded.dlq', 'communication.requested.dlq', 'communication.approved.dlq']

export function useDlqMessages(topic: string, max: number) {
  return useQuery({
    queryKey: keys.dlq(topic, max),
    queryFn: () => unwrap(api.GET('/api/v1/admin/dlq/messages', { params: { query: { topic, max } } })),
  })
}

export function useReplayDlq() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (request: ReplayDlqRequest) =>
      unwrap(api.POST('/api/v1/admin/dlq/replay', { body: request })),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ['admin', 'dlq'] }),
  })
}

// ------------------------------------------------------------------------------------------------ admin: AI usage

export const AI_USAGE_PERIODS = [1, 7, 30, 90] as const

export function useAiUsage(days: number) {
  return useQuery({
    queryKey: keys.aiUsage(days),
    queryFn: () => unwrap(api.GET('/api/v1/admin/ai-usage', { params: { query: { days } } })),
  })
}
