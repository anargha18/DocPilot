import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { server } from '../test/server'
import { authResponse, session as sessionFixture } from '../test/fixtures'
import { ApiError } from './errors'
import { getSession, needsRefresh, refreshSession, setSession, subscribe } from './session'

describe('refreshSession', () => {
  it('sends one request for concurrent callers, so the refresh token is never used twice', async () => {
    let calls = 0
    server.use(
      http.post('/api/v1/auth/refresh', async () => {
        calls += 1
        await new Promise((resolve) => setTimeout(resolve, 20))
        return HttpResponse.json(authResponse('fresh'))
      }),
    )
    const listener = vi.fn()
    const unsubscribe = subscribe(listener)

    const results = await Promise.all([refreshSession(), refreshSession(), refreshSession()])

    expect(calls).toBe(1)
    expect(results.map((s) => s?.accessToken)).toEqual(['fresh', 'fresh', 'fresh'])
    expect(getSession()?.accessToken).toBe('fresh')
    expect(listener).toHaveBeenCalledTimes(1)
    unsubscribe()
  })

  it('starts a new request after the previous one finished', async () => {
    let calls = 0
    server.use(
      http.post('/api/v1/auth/refresh', () => {
        calls += 1
        return HttpResponse.json(authResponse(`token-${calls}`))
      }),
    )
    await refreshSession()
    const second = await refreshSession()
    expect(calls).toBe(2)
    expect(second?.accessToken).toBe('token-2')
  })

  it('ends the session on 401', async () => {
    setSession(sessionFixture())
    server.use(http.post('/api/v1/auth/refresh', () => HttpResponse.json({ message: 'expired' }, { status: 401 })))

    await expect(refreshSession()).resolves.toBeNull()
    expect(getSession()).toBeNull()
  })

  it('keeps the session when the server fails, so an outage does not sign the user out', async () => {
    setSession(sessionFixture('kept'))
    server.use(http.post('/api/v1/auth/refresh', () => HttpResponse.json({ message: 'down' }, { status: 503 })))

    await expect(refreshSession()).rejects.toBeInstanceOf(ApiError)
    expect(getSession()?.accessToken).toBe('kept')
  })
})

describe('needsRefresh', () => {
  it('is true shortly before expiry', () => {
    const now = Date.now()
    expect(needsRefresh({ ...sessionFixture(), expiresAt: now + 10_000 })).toBe(true)
    expect(needsRefresh({ ...sessionFixture(), expiresAt: now + 600_000 })).toBe(false)
    expect(needsRefresh(null)).toBe(false)
  })
})
