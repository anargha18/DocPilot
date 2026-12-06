import { createBrowserRouter, Navigate, type RouteObject } from 'react-router'
import { AnonymousOnly, RequireAdmin, RequireAuth } from './auth/guards'
import { Layout } from './components/Layout'
import { DocumentsPage } from './pages/DocumentsPage'
import { NotFoundPage } from './pages/NotFoundPage'
import { RouteError } from './pages/RouteError'

// The document list is the landing page and ships in the main bundle; other pages load on first visit.
export const routes: RouteObject[] = [
  {
    errorElement: <RouteError />,
    children: [
      {
        element: <AnonymousOnly />,
        children: [
          { path: '/login', lazy: async () => ({ Component: (await import('./pages/LoginPage')).LoginPage }) },
          { path: '/register', lazy: async () => ({ Component: (await import('./pages/RegisterPage')).RegisterPage }) },
        ],
      },
      {
        element: <RequireAuth />,
        children: [
          {
            element: <Layout />,
            children: [
              { path: '/', element: <Navigate to="/documents" replace /> },
              { path: '/documents', element: <DocumentsPage /> },
              {
                path: '/documents/:id',
                lazy: async () => ({ Component: (await import('./pages/DocumentPage')).DocumentPage }),
              },
              {
                element: <RequireAdmin />,
                children: [
                  {
                    path: '/admin/dlq',
                    lazy: async () => ({ Component: (await import('./pages/AdminDlqPage')).AdminDlqPage }),
                  },
                  {
                    path: '/admin/ai-usage',
                    lazy: async () => ({ Component: (await import('./pages/AdminAiUsagePage')).AdminAiUsagePage }),
                  },
                ],
              },
              { path: '*', element: <NotFoundPage /> },
            ],
          },
        ],
      },
    ],
  },
]

export function createRouter() {
  return createBrowserRouter(routes)
}
