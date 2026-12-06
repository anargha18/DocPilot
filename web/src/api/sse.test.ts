import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../test/server'
import { communication, document, DOCUMENT_ID, session } from '../test/fixtures'
import { setSession } from './session'
import { backoffDelay, openDocumentStream, type DocumentEvent, type DocumentEventsSnapshot } from './sse'

function eventStream(chunks: string[]): ReadableStream<Uint8Array> {
  const encoder = new TextEncoder()
  return new ReadableStream({
    start(controller) {
      chunks.forEach((chunk) => controller.enqueue(encoder.encode(chunk)))
      // left open, like the real stream; the test closes it by aborting
    },
  })
}

describe('openDocumentStream', () => {
  it('sends the token in the header and delivers the snapshot and status events', async () => {
    setSession(session('sse-token'))
    let authorization: string | null = null
    let url = ''
    const snapshot: DocumentEventsSnapshot = { document: document(), communications: [communication()] }
    server.use(
      http.get('/api/v1/documents/:id/events', ({ request }) => {
        authorization = request.headers.get('Authorization')
        url = request.url
        return new HttpResponse(
          eventStream([
            `event: snapshot\ndata: ${JSON.stringify(snapshot)}\n\n`,
            ': heartbeat\n\n',
            'event: communication.generated\nid: e1\ndata: {"event":"communication.generated","documentId":"',
            `${DOCUMENT_ID}","communicationId":"c1","status":"DRAFT"}\n\n`,
          ]),
          { headers: { 'Content-Type': 'text/event-stream' } },
        )
      }),
    )
    const onSnapshot = vi.fn<(s: DocumentEventsSnapshot) => void>()
    const events: DocumentEvent[] = []
    const states: string[] = []

    const close = openDocumentStream(DOCUMENT_ID, {
      onSnapshot,
      onEvent: (event) => events.push(event),
      onState: (state) => states.push(state),
    })
    await vi.waitFor(() => expect(events).toHaveLength(1))
    close()

    expect(authorization).toBe('Bearer sse-token')
    expect(url).not.toContain('token')
    expect(onSnapshot).toHaveBeenCalledWith(snapshot)
    expect(events[0]).toMatchObject({ event: 'communication.generated', communicationId: 'c1', status: 'DRAFT' })
    expect(states.slice(0, 2)).toEqual(['connecting', 'live'])
  })

  it('stops without reconnecting when the document is not found', async () => {
    setSession(session())
    let calls = 0
    server.use(
      http.get('/api/v1/documents/:id/events', () => {
        calls += 1
        return HttpResponse.json({ status: 404, error: 'Not Found', message: 'Document not found' }, { status: 404 })
      }),
    )
    const onFatal = vi.fn()
    const states: string[] = []
    openDocumentStream(DOCUMENT_ID, { onSnapshot: vi.fn(), onEvent: vi.fn(), onFatal, onState: (s) => states.push(s) })

    await vi.waitFor(() => expect(onFatal).toHaveBeenCalledOnce())
    expect(onFatal.mock.calls[0]?.[0]).toMatchObject({ status: 404 })
    expect(states.at(-1)).toBe('closed')
    expect(calls).toBe(1)
  })
})

describe('backoffDelay', () => {
  it('grows and caps at 10 s', () => {
    expect([1, 2, 3, 4, 9].map(backoffDelay)).toEqual([1_000, 2_000, 5_000, 10_000, 10_000])
  })
})
