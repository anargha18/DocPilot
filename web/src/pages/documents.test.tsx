import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { server } from '../test/server'
import {
  analysis,
  auditEvent,
  communication,
  document,
  DOCUMENT_ID,
  page,
  session,
} from '../test/fixtures'
import { renderApp } from '../test/render'

const pdf = (name = 'plan.pdf', size = 1024) => new File([new Uint8Array(size)], name, { type: 'application/pdf' })

describe('DocumentsPage', () => {
  it('lists the documents with their status', async () => {
    server.use(
      http.get('/api/v1/documents', () =>
        HttpResponse.json(page([document(), document({ id: 'd2', filename: 'memo.txt', status: 'PROCESSING' })])),
      ),
    )
    renderApp('/documents', { session: session() })
    const list = await screen.findByRole('list')
    expect(within(list).getByText('launch-plan.pdf')).toBeInTheDocument()
    expect(within(list).getByText('Ready')).toBeInTheDocument()
    expect(within(list).getByText('Analysing')).toBeInTheDocument()
    expect(screen.getByText('2 documents')).toBeInTheDocument()
  })

  it('shows an empty state', async () => {
    server.use(http.get('/api/v1/documents', () => HttpResponse.json(page([]))))
    renderApp('/documents', { session: session() })
    expect(await screen.findByText('No documents yet')).toBeInTheDocument()
  })

  it('uploads a file and opens its page', async () => {
    let multipart = ''
    server.use(
      http.get('/api/v1/documents', () => HttpResponse.json(page([]))),
      http.post('/api/v1/documents', async ({ request }) => {
        // request.formData() cannot parse files under jsdom; the raw multipart body is enough here
        multipart = `${request.headers.get('Content-Type')}\n${await request.text()}`
        return HttpResponse.json(document({ status: 'UPLOADED' }), { status: 201 })
      }),
      http.get(`/api/v1/documents/${DOCUMENT_ID}`, () => HttpResponse.json(document({ status: 'UPLOADED' }))),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/communications`, () => HttpResponse.json([])),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/activities`, () => HttpResponse.json([auditEvent()])),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/events`, () => new HttpResponse(null, { status: 204 })),
    )
    const { router } = renderApp('/documents', { session: session() })
    await userEvent.upload(await screen.findByLabelText('Upload a document'), pdf())

    await waitFor(() => expect(router.state.location.pathname).toBe(`/documents/${DOCUMENT_ID}`))
    // (Vitest's jsdom bridge renames the file to "blob"; browsers keep the name)
    expect(multipart).toMatch(/^multipart\/form-data; boundary=/)
    expect(multipart).toMatch(/Content-Disposition: form-data; name="file"; filename="/)
    expect(await screen.findByText(/reading and analysing the document/)).toBeInTheDocument()
  })

  it('rejects unsupported and oversized files before uploading', async () => {
    server.use(http.get('/api/v1/documents', () => HttpResponse.json(page([]))))
    const user = userEvent.setup({ applyAccept: false })
    renderApp('/documents', { session: session() })
    const input = await screen.findByLabelText('Upload a document')

    await user.upload(input, new File(['MZ'], 'tool.exe'))
    expect(await screen.findByRole('alert')).toHaveTextContent('only PDF, DOCX and TXT files are supported')

    await user.upload(input, pdf('big.pdf', 10 * 1024 * 1024 + 1))
    expect(await screen.findByRole('alert')).toHaveTextContent('larger than 10 MB')
  })

  it('explains when the server rejects the content type', async () => {
    server.use(
      http.get('/api/v1/documents', () => HttpResponse.json(page([]))),
      http.post('/api/v1/documents', () =>
        HttpResponse.json({ status: 415, error: 'Unsupported Media Type', message: 'x' }, { status: 415 }),
      ),
    )
    renderApp('/documents', { session: session() })
    await userEvent.upload(await screen.findByLabelText('Upload a document'), pdf('invoice.pdf'))
    expect(await screen.findByRole('alert')).toHaveTextContent('not a real PDF, DOCX or text document')
  })
})

describe('DocumentPage', () => {
  function documentHandlers(communications = [communication()]) {
    return [
      http.get(`/api/v1/documents/${DOCUMENT_ID}`, () => HttpResponse.json(document())),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/analysis`, () => HttpResponse.json(analysis())),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/communications`, () => HttpResponse.json(communications)),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/activities`, () =>
        HttpResponse.json([
          auditEvent(),
          auditEvent({ id: 2, action: 'DOCUMENT_ANALYZED', actor: 'system', occurredAt: '2026-12-05T09:01:00Z' }),
        ]),
      ),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/events`, () => new HttpResponse(null, { status: 204 })),
    ]
  }

  it('shows the analysis, drafts and activity of a ready document', async () => {
    server.use(...documentHandlers())
    renderApp(`/documents/${DOCUMENT_ID}`, { session: session() })

    expect(await screen.findByRole('heading', { name: 'launch-plan.pdf' })).toBeInTheDocument()
    expect(await screen.findByText(/launches on 1 March with live status updates/)).toBeInTheDocument()
    expect(screen.getByText('Product announcement')).toBeInTheDocument()
    expect(screen.getByText('Available to all customers')).toBeInTheDocument()
    expect(await screen.findByText('DocPilot 1.0 is here')).toBeInTheDocument()
    expect(screen.getByText('Document analysed')).toBeInTheDocument()
    expect(screen.getByText(/^DocPilot ·/)).toBeInTheDocument()
  })

  it('requests a social draft with tone and platform', async () => {
    let body: unknown
    const requested = communication({ type: 'SOCIAL', subject: null, body: null, status: 'REQUESTED' })
    let stored: typeof requested[] = []
    // MSW uses the first matching handler: the stateful list goes before the shared ones
    server.use(
      http.get(`/api/v1/documents/${DOCUMENT_ID}/communications`, () => HttpResponse.json(stored)),
      http.post(`/api/v1/documents/${DOCUMENT_ID}/communications`, async ({ request }) => {
        body = await request.json()
        stored = [requested]
        return HttpResponse.json(requested, { status: 202 })
      }),
      ...documentHandlers([]),
    )
    renderApp(`/documents/${DOCUMENT_ID}`, { session: session() })
    await userEvent.click(await screen.findByRole('radio', { name: /Social post/ }))
    await userEvent.selectOptions(screen.getByLabelText('Tone'), 'Friendly')
    await userEvent.selectOptions(screen.getByLabelText('Platform'), 'LinkedIn')
    await userEvent.click(screen.getByRole('button', { name: 'Generate draft' }))

    expect(await screen.findByText('Writing the draft…')).toBeInTheDocument()
    expect(body).toEqual({ type: 'SOCIAL', tone: 'Friendly', targetPlatform: 'LinkedIn' })
  })

  it('shows a not-found page for another user\'s document', async () => {
    server.use(
      http.get(`/api/v1/documents/${DOCUMENT_ID}`, () => HttpResponse.json({ message: 'not found' }, { status: 404 })),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/communications`, () => HttpResponse.json({}, { status: 404 })),
      http.get(`/api/v1/documents/${DOCUMENT_ID}/events`, () => HttpResponse.json({}, { status: 404 })),
    )
    renderApp(`/documents/${DOCUMENT_ID}`, { session: session() })
    expect(await screen.findByText('This document does not exist')).toBeInTheDocument()
  })
})
