import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { setSession } from '../api/session'
import type { CommunicationResponse } from '../api/types'
import { server } from '../test/server'
import { communication, EMAIL_ID, session } from '../test/fixtures'
import { renderWithQuery } from '../test/render'
import { CommunicationCard } from './CommunicationCard'

function renderCard(value: CommunicationResponse) {
  setSession(session())
  return renderWithQuery(<CommunicationCard communication={value} />)
}

describe('CommunicationCard', () => {
  it('asks for confirmation before approving', async () => {
    let approved = 0
    server.use(
      http.post(`/api/v1/communications/${EMAIL_ID}/approve`, () => {
        approved += 1
        return HttpResponse.json(communication({ status: 'APPROVED' }))
      }),
      http.get('/api/v1/documents/:id/*', () => HttpResponse.json([])),
    )
    renderCard(communication())

    await userEvent.click(screen.getByRole('button', { name: 'Approve…' }))
    expect(approved).toBe(0)
    expect(screen.getByText(/Send this email now\?/)).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Approve and send' }))
    await screen.findByRole('button', { name: 'Approve and send' })
    expect(approved).toBe(1)
  })

  it('allows exactly one edit', async () => {
    let sent: unknown
    server.use(
      http.patch(`/api/v1/communications/${EMAIL_ID}`, async ({ request }) => {
        sent = await request.json()
        return HttpResponse.json(communication({ subject: 'New subject', body: 'New body', editCount: 1 }))
      }),
      http.get('/api/v1/documents/:id/*', () => HttpResponse.json([])),
    )
    const { rerender } = renderCard(communication())

    await userEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const subject = screen.getByLabelText('Subject')
    await userEvent.clear(subject)
    await userEvent.type(subject, 'New subject')
    const body = screen.getByLabelText('Body')
    await userEvent.clear(body)
    await userEvent.type(body, 'New body')
    await userEvent.click(screen.getByRole('button', { name: 'Save edit' }))

    expect(await screen.findByRole('button', { name: 'Approve…' })).toBeInTheDocument()
    expect(sent).toEqual({ subject: 'New subject', body: 'New body' })

    // The list refetch delivers the edited communication
    rerender(<CommunicationCard communication={communication({ subject: 'New subject', body: 'New body', editCount: 1 })} />)
    expect(screen.queryByRole('button', { name: 'Edit' })).not.toBeInTheDocument()
    expect(screen.getByText('Edited once · no further edits')).toBeInTheDocument()
  })

  it('enforces the 280-character limit for social posts', async () => {
    renderCard(communication({ type: 'SOCIAL', subject: null, body: 'Short post' }))
    await userEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const post = screen.getByLabelText('Post')
    await userEvent.clear(post)
    await userEvent.click(post)
    await userEvent.paste('x'.repeat(281))
    expect(screen.getByText('Too long: 281 / 280 characters')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Save edit' })).toBeDisabled()
  })

  it('offers a retry after generation failed', async () => {
    let retried = false
    server.use(
      http.post(`/api/v1/communications/${EMAIL_ID}/retry`, () => {
        retried = true
        return HttpResponse.json(communication({ status: 'REQUESTED', body: null }), { status: 202 })
      }),
      http.get('/api/v1/documents/:id/*', () => HttpResponse.json([])),
    )
    renderCard(communication({ status: 'GENERATION_FAILED', body: null, subject: null, failureReason: 'AI provider timed out' }))
    expect(screen.getByRole('alert')).toHaveTextContent('AI provider timed out')
    await userEvent.click(screen.getByRole('button', { name: 'Try again' }))
    await screen.findByRole('button', { name: 'Try again' })
    expect(retried).toBe(true)
  })

  it('shows delivery results', () => {
    renderCard(communication({ status: 'SENT', sentAt: new Date().toISOString(), destination: 'team@example.com' }))
    expect(screen.getByRole('status')).toHaveTextContent('Sent just now to team@example.com')
    expect(screen.queryByRole('button', { name: 'Approve…' })).not.toBeInTheDocument()
  })

  it('labels a simulated X delivery instead of claiming it was published', () => {
    renderCard(
      communication({
        type: 'SOCIAL',
        subject: null,
        status: 'SENT',
        sentAt: new Date().toISOString(),
        destination: 'X',
        externalId: 'simulated-123',
        deliverySimulated: true,
      }),
    )
    expect(screen.getByText(/Simulated delivery:/)).toBeInTheDocument()
    expect(screen.getByText(/not published to X/)).toBeInTheDocument()
    expect(screen.queryByText(/^Sent /)).not.toBeInTheDocument()
  })

  it('lists the cited sources and flags quotes that were not found', async () => {
    renderCard(
      communication({
        editCount: 1,
        citations: [
          { sourceId: 'S1', chunkIndex: 0, quote: 'DocPilot 1.0 launches on 1 March', verified: true },
          { sourceId: 'S3', chunkIndex: 2, quote: 'roughly a hundred customers', verified: false },
        ],
      }),
    )
    const toggle = screen.getByRole('button', { name: /2 sources/ })
    expect(toggle).toHaveTextContent('1 not found word for word')
    expect(toggle).toHaveTextContent('docpilot-mock · email v1')
    expect(screen.queryByRole('list', { name: 'Sources' })).not.toBeInTheDocument()

    await userEvent.click(toggle)
    const list = screen.getByRole('list', { name: 'Sources' })
    expect(list).toHaveTextContent('S1')
    expect(list).toHaveTextContent('“DocPilot 1.0 launches on 1 March”')
    expect(screen.getByLabelText('Quote found in the document')).toBeInTheDocument()
    expect(screen.getByLabelText('Quote not found word for word in the document')).toBeInTheDocument()
    expect(list).toHaveTextContent('Sources refer to the generated version')
  })

  it('says when a draft cites no sources', () => {
    renderCard(communication({ citations: [] }))
    expect(screen.getByRole('button', { name: /No sources cited/ })).toBeDisabled()
  })

  it('shows the server error when an action fails', async () => {
    server.use(
      http.post(`/api/v1/communications/${EMAIL_ID}/reject`, () =>
        HttpResponse.json({ status: 409, error: 'Conflict', message: 'Communication is already APPROVED' }, { status: 409 }),
      ),
    )
    renderCard(communication())
    await userEvent.click(screen.getByRole('button', { name: 'Reject' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Communication is already APPROVED')
  })
})
