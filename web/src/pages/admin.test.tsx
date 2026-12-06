import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import type { AiUsage } from '../api/types'
import { page, session } from '../test/fixtures'
import { renderApp } from '../test/render'
import { server } from '../test/server'

const admin = () => session('admin', { role: 'ADMIN', roles: ['USER', 'ADMIN'] })

function usage(overrides: Partial<AiUsage> = {}): AiUsage {
  return {
    since: '2026-11-29T10:00:00Z',
    totalCalls: 42,
    failedCalls: 2,
    tokensIn: 125_000,
    tokensOut: 9_800,
    totalCostUsd: 0.0421,
    unpricedCalls: 3,
    byOperation: [
      { operation: 'EMAIL_GENERATION', model: 'gpt-test', calls: 20, failures: 1, tokensIn: 60_000, tokensOut: 5_000, costUsd: 0.02, avgLatencyMs: 1830.4 },
      { operation: 'ANALYSIS', model: 'other-model', calls: 3, failures: 0, tokensIn: 9_000, tokensOut: 800, costUsd: null, avgLatencyMs: 2400 },
    ],
    recentFailures: [
      { at: '2026-12-05T10:00:00Z', operation: 'EMAIL_GENERATION', model: 'gpt-test', promptVersion: 'email.v1@df799fa326dd', documentId: null, error: 'IllegalStateException: 429 Too Many Requests' },
    ],
    ...overrides,
  }
}

describe('AI usage (admin)', () => {
  it('shows totals, the breakdown and recent failures; the period is a query parameter', async () => {
    const requestedDays: string[] = []
    server.use(
      http.get('/api/v1/documents', () => HttpResponse.json(page([]))),
      http.get('/api/v1/admin/ai-usage', ({ request }) => {
        requestedDays.push(new URL(request.url).searchParams.get('days') ?? '')
        return HttpResponse.json(usage())
      }),
    )
    renderApp('/admin/ai-usage', { session: admin() })

    expect(await screen.findByRole('heading', { name: 'AI usage' })).toBeInTheDocument()
    expect(await screen.findByText('42')).toBeInTheDocument()
    expect(screen.getByText('2 (5%)')).toBeInTheDocument()
    expect(screen.getByText('125k / 9.8k')).toBeInTheDocument()
    expect(screen.getByText('$0.04')).toBeInTheDocument()
    expect(screen.getByText('3 calls without a configured price')).toBeInTheDocument()
    expect(screen.getByRole('cell', { name: 'other-model' })).toBeInTheDocument()
    expect(screen.getByText('IllegalStateException: 429 Too Many Requests')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'AI usage' })).toBeInTheDocument()

    await userEvent.selectOptions(screen.getByLabelText('Period'), '30')
    await waitFor(() => expect(requestedDays).toEqual(['7', '30']))
  })

  it('has an empty state', async () => {
    server.use(
      http.get('/api/v1/documents', () => HttpResponse.json(page([]))),
      http.get('/api/v1/admin/ai-usage', () =>
        HttpResponse.json(usage({ totalCalls: 0, failedCalls: 0, byOperation: [], recentFailures: [] })),
      ),
    )
    renderApp('/admin/ai-usage', { session: admin() })
    expect(await screen.findByText('No model calls in this period')).toBeInTheDocument()
  })

  it('is not reachable for regular users', async () => {
    server.use(http.get('/api/v1/documents', () => HttpResponse.json(page([]))))
    const { router } = renderApp('/admin/ai-usage', { session: session() })
    await waitFor(() => expect(router.state.location.pathname).toBe('/documents'))
    expect(screen.queryByRole('link', { name: 'AI usage' })).not.toBeInTheDocument()
  })
})
