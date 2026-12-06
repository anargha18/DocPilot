import { createContext, use } from 'react'
import type { UserResponse } from '../api/types'

export interface AuthState {
  /** 'restoring' while the refresh cookie is exchanged on page load. */
  status: 'restoring' | 'authenticated' | 'anonymous'
  user: UserResponse | null
  isAdmin: boolean
  /** The session could not be restored because the server was unreachable (not because it expired). */
  restoreError: boolean
  login: (email: string, password: string) => Promise<void>
  logout: () => Promise<void>
}

export const AuthContext = createContext<AuthState | null>(null)

export function useAuth(): AuthState {
  const state = use(AuthContext)
  if (!state) {
    throw new Error('useAuth must be used inside <AuthProvider>')
  }
  return state
}
