import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render } from '@testing-library/react'
import type { ReactElement, ReactNode } from 'react'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { setSession, type Session } from '../api/session'
import { AuthProvider } from '../auth/AuthProvider'
import { routes } from '../router'

function testQueryClient() {
  return new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
}

/** Renders the whole app at a path, optionally already signed in (otherwise the session is restored via refresh). */
export function renderApp(path: string, options: { session?: Session } = {}) {
  if (options.session) {
    setSession(options.session)
  }
  const router = createMemoryRouter(routes, { initialEntries: [path] })
  const queryClient = testQueryClient()
  const result = render(
    <QueryClientProvider client={queryClient}>
      <AuthProvider>
        <RouterProvider router={router} />
      </AuthProvider>
    </QueryClientProvider>,
  )
  return { ...result, router, queryClient }
}

/** Renders one component with a query client (no router, no auth). */
export function renderWithQuery(ui: ReactElement) {
  const queryClient = testQueryClient()
  const wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={queryClient}>{children}</QueryClientProvider>
  )
  return { ...render(ui, { wrapper }), queryClient }
}
