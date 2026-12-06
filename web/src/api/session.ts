import { ApiError } from './errors'
import type { AuthResponse, UserResponse } from './types'

/**
 * The login session (ADR-0009, ADR-0010).
 *
 * - The access token lives only in memory (never in localStorage), so injected scripts cannot read it after a
 *   reload and it never outlives the tab.
 * - The refresh token is an HttpOnly cookie the browser sends to /api/v1/auth/refresh; this code never sees it.
 * - Refreshing must never run twice in parallel: the server treats a second use of the same refresh token as theft
 *   and ends the session. One in-flight promise covers this tab (React StrictMode runs effects twice); a Web Lock
 *   serialises tabs, so the second tab refreshes with the cookie the first one just received.
 */
export interface Session {
  accessToken: string
  /** Epoch milliseconds when the access token expires. */
  expiresAt: number
  user: UserResponse
}

type Listener = (session: Session | null) => void

const REFRESH_LOCK = 'docpilot-refresh'
const CHANNEL = 'docpilot-session'

let current: Session | null = null
let refreshing: Promise<Session | null> | null = null
const listeners = new Set<Listener>()

const channel: BroadcastChannel | null =
  typeof BroadcastChannel === 'undefined' ? null : new BroadcastChannel(CHANNEL)
channel?.addEventListener('message', (event: MessageEvent) => {
  // Another tab logged out: the shared refresh cookie is gone, so this tab's session is over too
  if (event.data === 'logout') {
    setSession(null)
  }
})

export function apiUrl(path: string): string {
  return new URL(path, globalThis.location.origin).toString()
}

export function getSession(): Session | null {
  return current
}

export function setSession(session: Session | null): void {
  current = session
  listeners.forEach((listener) => listener(session))
}

export function subscribe(listener: Listener): () => void {
  listeners.add(listener)
  return () => listeners.delete(listener)
}

export function toSession(response: AuthResponse, now: number = Date.now()): Session {
  return { accessToken: response.accessToken, expiresAt: now + response.expiresIn * 1000, user: response.user }
}

/** True when the token is missing or expires within {@link marginMs}. */
export function needsRefresh(session: Session | null, marginMs = 30_000): boolean {
  return session !== null && session.expiresAt - Date.now() < marginMs
}

/**
 * Exchanges the refresh cookie for a new access token. Resolves to null when there is no valid session (401); throws
 * on network errors and other failures so a temporary outage does not log the user out.
 */
export function refreshSession(): Promise<Session | null> {
  refreshing ??= withRefreshLock(doRefresh).finally(() => {
    refreshing = null
  })
  return refreshing
}

async function doRefresh(): Promise<Session | null> {
  const response = await fetch(apiUrl('/api/v1/auth/refresh'), { method: 'POST', credentials: 'same-origin' })
  if (response.ok) {
    const session = toSession((await response.json()) as AuthResponse)
    setSession(session)
    return session
  }
  if (response.status === 401) {
    setSession(null)
    return null
  }
  throw await ApiError.fromResponse(response)
}

function withRefreshLock<T>(task: () => Promise<T>): Promise<T> {
  const locks = globalThis.navigator?.locks
  return locks?.request ? locks.request(REFRESH_LOCK, task) : task()
}

export async function login(email: string, password: string): Promise<Session> {
  const session = toSession(await postJson<AuthResponse>('/api/v1/auth/login', { email, password }))
  setSession(session)
  return session
}

export async function register(email: string, password: string, displayName: string | null): Promise<UserResponse> {
  return postJson<UserResponse>('/api/v1/auth/register', { email, password, displayName })
}

export async function logout(): Promise<void> {
  try {
    await fetch(apiUrl('/api/v1/auth/logout'), { method: 'POST', credentials: 'same-origin' })
  } finally {
    setSession(null)
    channel?.postMessage('logout')
  }
}

async function postJson<T>(path: string, body: unknown): Promise<T> {
  const response = await fetch(apiUrl(path), {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  if (!response.ok) {
    throw await ApiError.fromResponse(response)
  }
  return (await response.json()) as T
}
