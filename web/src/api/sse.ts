import { createParser } from 'eventsource-parser'
import { ApiError } from './errors'
import { apiUrl, getSession, needsRefresh, refreshSession } from './session'
import type { CommunicationResponse, DocumentResponse } from './types'

/**
 * Server-Sent Events for one document (ADR-0008), read with fetch so the access token travels in the Authorization
 * header: EventSource cannot set headers, and a token in the URL would end up in logs and history (ADR-0009).
 */
export type StreamState = 'connecting' | 'live' | 'reconnecting' | 'closed'

export interface DocumentEventsSnapshot {
  document: DocumentResponse
  communications: CommunicationResponse[]
}

/** A status change; only ids and statuses are streamed, texts stay behind the REST API. */
export interface DocumentEvent {
  event: string
  documentId: string
  communicationId?: string
  type?: string
  status?: string
  reason?: string
  attempt?: number
  destination?: string
  category?: string
}

export interface StreamHandlers {
  onSnapshot: (snapshot: DocumentEventsSnapshot) => void
  onEvent: (event: DocumentEvent) => void
  onState?: (state: StreamState) => void
  /** The stream cannot be opened (document gone, not allowed, or signed out); no reconnect follows. */
  onFatal?: (error: ApiError) => void
}

const BACKOFF_MS = [1_000, 2_000, 5_000, 10_000]

export function backoffDelay(attempt: number): number {
  return BACKOFF_MS[Math.min(attempt, BACKOFF_MS.length) - 1] ?? BACKOFF_MS[0]!
}

/** Opens the stream and keeps it open (reconnecting with back-off) until the returned function is called. */
export function openDocumentStream(documentId: string, handlers: StreamHandlers): () => void {
  const controller = new AbortController()
  void run(documentId, handlers, controller.signal)
  return () => controller.abort()
}

async function run(documentId: string, handlers: StreamHandlers, signal: AbortSignal): Promise<void> {
  let attempt = 0
  while (!signal.aborted) {
    handlers.onState?.(attempt === 0 ? 'connecting' : 'reconnecting')
    try {
      let session = getSession()
      if (needsRefresh(session)) {
        session = await refreshSession()
      }
      const response = await fetch(apiUrl(`/api/v1/documents/${encodeURIComponent(documentId)}/events`), {
        headers: {
          Accept: 'text/event-stream',
          ...(session ? { Authorization: `Bearer ${session.accessToken}` } : {}),
        },
        cache: 'no-store',
        signal,
      })
      if (response.status === 401) {
        if (!(await refreshSession())) {
          return fatal(handlers, await ApiError.fromResponse(response))
        }
      } else if (response.status === 403 || response.status === 404) {
        return fatal(handlers, await ApiError.fromResponse(response))
      } else if (!response.ok || !response.body) {
        throw await ApiError.fromResponse(response)
      } else {
        attempt = 0
        handlers.onState?.('live')
        await read(response.body, handlers, signal)
      }
    } catch {
      if (signal.aborted) {
        break
      }
    }
    if (signal.aborted) {
      break
    }
    attempt += 1
    handlers.onState?.('reconnecting')
    await sleep(backoffDelay(attempt), signal)
  }
  handlers.onState?.('closed')
}

function fatal(handlers: StreamHandlers, error: ApiError): void {
  handlers.onFatal?.(error)
  handlers.onState?.('closed')
}

async function read(body: ReadableStream<Uint8Array>, handlers: StreamHandlers, signal: AbortSignal): Promise<void> {
  const parser = createParser({
    onEvent: (message) => {
      let data: unknown
      try {
        data = JSON.parse(message.data)
      } catch {
        return
      }
      if (message.event === 'snapshot') {
        handlers.onSnapshot(data as DocumentEventsSnapshot)
      } else {
        handlers.onEvent({ ...(data as DocumentEvent), event: message.event ?? (data as DocumentEvent).event })
      }
    },
  })
  const reader = body.getReader()
  const decoder = new TextDecoder()
  const cancel = () => void reader.cancel().catch(() => undefined)
  signal.addEventListener('abort', cancel, { once: true })
  try {
    for (;;) {
      const { done, value } = await reader.read()
      if (done) {
        return
      }
      parser.feed(decoder.decode(value, { stream: true }))
    }
  } finally {
    signal.removeEventListener('abort', cancel)
  }
}

function sleep(ms: number, signal: AbortSignal): Promise<void> {
  return new Promise((resolve) => {
    const timer = setTimeout(resolve, ms)
    signal.addEventListener(
      'abort',
      () => {
        clearTimeout(timer)
        resolve()
      },
      { once: true },
    )
  })
}
