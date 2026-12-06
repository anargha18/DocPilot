import { Navigate, Outlet, useLocation } from 'react-router'
import { FullPageSpinner } from '../components/ui'
import { useAuth } from './context'

/** Routes for signed-in users; everyone else goes to the login page and comes back afterwards. */
export function RequireAuth() {
  const { status } = useAuth()
  const location = useLocation()
  if (status === 'restoring') {
    return <FullPageSpinner label="Restoring your session" />
  }
  if (status === 'anonymous') {
    return <Navigate to="/login" replace state={{ from: location.pathname + location.search }} />
  }
  return <Outlet />
}

/** Admin-only routes. The API enforces the role; this only avoids showing a page that cannot load. */
export function RequireAdmin() {
  const { isAdmin } = useAuth()
  return isAdmin ? <Outlet /> : <Navigate to="/documents" replace />
}

/** Login and registration: signed-in users are sent on to their documents. */
export function AnonymousOnly() {
  const { status } = useAuth()
  const location = useLocation()
  if (status === 'restoring') {
    return <FullPageSpinner label="Loading" />
  }
  if (status === 'authenticated') {
    const from = (location.state as { from?: string } | null)?.from
    return <Navigate to={from && from.startsWith('/') && !from.startsWith('//') ? from : '/documents'} replace />
  }
  return <Outlet />
}
