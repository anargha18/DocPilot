import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { server } from '../test/server'
import { authResponse, page, session } from '../test/fixtures'
import { ApiError } from './errors'
import { api, unwrap } from './http'
import { getSession, setSession } from './session'

describe('authFetch', () => {
  it('sends the access token', async () => {
    setSession(session('token-a'))
    let authorization: string | null = null
    server.use(
      http.get('/api/v1/documents', ({ request }) => {
        authorization = request.headers.get('Authorization')
        return HttpResponse.json(page([]))
      }),
    )
    await unwrap(api.GET('/api/v1/documents', { params: { query: { page: 0, size: 20 } } }))
    expect(authorization).toBe('Bearer token-a')
  })

  it('refreshes once on 401 and repeats the request with the new token and the same body', async () => {
    setSession(session('stale'))
    const seen: Array<{ token: string | null; body: unknown }> = []
    server.use(
      http.post('/api/v1/auth/refresh', () => HttpResponse.json(authResponse('renewed'))),
      http.post('/api/v1/documents/:id/communications', async ({ request }) => {
        const token = request.headers.get('Authorization')
        seen.push({ token, body: await request.json() })
        return token === 'Bearer renewed'
          ? HttpResponse.json({ id: 'c1' }, { status: 202 })
          : HttpResponse.json({ message: 'expired' }, { status: 401 })
      }),
    )

    await unwrap(
      api.POST('/api/v1/documents/{id}/communications', { params: { path: { id: 'd1' } }, body: { type: 'EMAIL' } }),
    )

    expect(seen).toEqual([
      { token: 'Bearer stale', body: { type: 'EMAIL' } },
      { token: 'Bearer renewed', body: { type: 'EMAIL' } },
    ])
    expect(getSession()?.accessToken).toBe('renewed')
  })

  it('refreshes before the request when the token is about to expire', async () => {
    setSession({ ...session('old'), expiresAt: Date.now() + 5_000 })
    let authorization: string | null = null
    server.use(
      http.post('/api/v1/auth/refresh', () => HttpResponse.json(authResponse('new'))),
      http.get('/api/v1/documents', ({ request }) => {
        authorization = request.headers.get('Authorization')
        return HttpResponse.json(page([]))
      }),
    )
    await unwrap(api.GET('/api/v1/documents', { params: { query: { page: 0, size: 20 } } }))
    expect(authorization).toBe('Bearer new')
  })

  it('gives up when the session cannot be renewed', async () => {
    setSession(session('stale'))
    let attempts = 0
    server.use(
      http.post('/api/v1/auth/refresh', () => HttpResponse.json({ message: 'gone' }, { status: 401 })),
      http.get('/api/v1/documents', () => {
        attempts += 1
        return HttpResponse.json({ status: 401, error: 'Unauthorized', message: 'expired' }, { status: 401 })
      }),
    )
    const error = await unwrap(api.GET('/api/v1/documents', { params: { query: { page: 0, size: 20 } } })).catch(
      (e: unknown) => e,
    )
    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).status).toBe(401)
    expect(attempts).toBe(1)
    expect(getSession()).toBeNull()
  })

  it('exposes the server message and Retry-After', async () => {
    setSession(session())
    server.use(
      http.get('/api/v1/documents', () =>
        HttpResponse.json(
          { timestamp: '', status: 429, error: 'Too Many Requests', message: 'Rate limit exceeded' },
          { status: 429, headers: { 'Retry-After': '12' } },
        ),
      ),
    )
    const error = (await unwrap(api.GET('/api/v1/documents', { params: { query: { page: 0, size: 20 } } })).catch(
      (e: unknown) => e,
    )) as ApiError
    expect(error.status).toBe(429)
    expect(error.message).toBe('Rate limit exceeded')
    expect(error.retryAfter).toBe(12)
  })
})
