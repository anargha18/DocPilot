import { Activity, FileText, LogOut, ShieldAlert } from 'lucide-react'
import { useState, type ReactNode } from 'react'
import { NavLink, Outlet, useNavigate } from 'react-router'
import { useAuth } from '../auth/context'
import { cn } from '../lib/cn'
import { Button } from './ui'

function NavItem({ to, icon, children }: { to: string; icon: ReactNode; children: string }) {
  return (
    <NavLink
      to={to}
      className={({ isActive }) =>
        cn(
          'inline-flex items-center gap-1.5 rounded-md px-3 py-1.5 text-sm font-medium transition-colors',
          isActive ? 'bg-slate-100 text-slate-900' : 'text-slate-600 hover:bg-slate-50 hover:text-slate-900',
        )
      }
    >
      {icon}
      {children}
    </NavLink>
  )
}

export function Layout() {
  const { user, isAdmin, logout } = useAuth()
  const navigate = useNavigate()
  const [signingOut, setSigningOut] = useState(false)

  const signOut = async () => {
    setSigningOut(true)
    try {
      await logout()
    } finally {
      setSigningOut(false)
      navigate('/login', { replace: true })
    }
  }

  return (
    <div className="min-h-screen">
      <header className="sticky top-0 z-10 border-b border-slate-200 bg-white/90 backdrop-blur">
        <div className="mx-auto flex h-14 max-w-6xl items-center gap-6 px-4 sm:px-6">
          <NavLink to="/documents" className="flex items-center gap-2 font-semibold text-slate-900">
            <img src="/favicon.svg" alt="" className="size-7" />
            DocPilot
          </NavLink>
          <nav aria-label="Main" className="flex items-center gap-1">
            <NavItem to="/documents" icon={<FileText aria-hidden className="size-4" />}>
              Documents
            </NavItem>
            {isAdmin ? (
              <>
                <NavItem to="/admin/dlq" icon={<ShieldAlert aria-hidden className="size-4" />}>
                  Dead letters
                </NavItem>
                <NavItem to="/admin/ai-usage" icon={<Activity aria-hidden className="size-4" />}>
                  AI usage
                </NavItem>
              </>
            ) : null}
          </nav>
          <div className="ml-auto flex items-center gap-3">
            <span className="hidden text-sm text-slate-600 sm:inline" title={user?.email}>
              {user?.displayName || user?.email}
            </span>
            <Button variant="ghost" size="sm" onClick={signOut} loading={signingOut} icon={<LogOut aria-hidden className="size-4" />}>
              Sign out
            </Button>
          </div>
        </div>
      </header>
      <main className="mx-auto max-w-6xl px-4 py-8 sm:px-6">
        <Outlet />
      </main>
    </div>
  )
}
