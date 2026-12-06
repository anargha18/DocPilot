import { useQueryClient } from '@tanstack/react-query'
import { useCallback, useEffect, useMemo, useState, type ReactNode } from 'react'
import * as sessions from '../api/session'
import { AuthContext, type AuthState } from './context'

/**
 * Restores the session on load (the refresh cookie survives reloads, the access token does not) and exposes
 * login/logout. Session state itself lives in api/session.ts so non-React code (fetch wrapper, SSE) shares it.
 */
export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient()
  const [session, setSession] = useState<sessions.Session | null>(sessions.getSession())
  const [restoring, setRestoring] = useState(sessions.getSession() === null)
  const [restoreError, setRestoreError] = useState(false)

  useEffect(() => sessions.subscribe(setSession), [])

  useEffect(() => {
    if (sessions.getSession() !== null) {
      return
    }
    let active = true
    sessions
      .refreshSession()
      .then(() => active && setRestoreError(false))
      .catch(() => active && setRestoreError(true))
      .finally(() => active && setRestoring(false))
    return () => {
      active = false
    }
  }, [])

  // Signed out (here or in another tab): forget every cached response of the previous user
  useEffect(() => {
    if (session === null) {
      queryClient.clear()
    }
  }, [session, queryClient])

  const login = useCallback(async (email: string, password: string) => {
    await sessions.login(email, password)
  }, [])

  const logout = useCallback(async () => {
    await sessions.logout()
  }, [])

  const value = useMemo<AuthState>(
    () => ({
      status: restoring ? 'restoring' : session ? 'authenticated' : 'anonymous',
      user: session?.user ?? null,
      isAdmin: session?.user.roles.includes('ADMIN') ?? false,
      restoreError,
      login,
      logout,
    }),
    [restoring, session, restoreError, login, logout],
  )

  return <AuthContext value={value}>{children}</AuthContext>
}
