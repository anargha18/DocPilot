import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { server } from '../test/server'
import { authResponse, page, session, user } from '../test/fixtures'
import { renderApp } from '../test/render'

const noSession = () => http.post('/api/v1/auth/refresh', () => HttpResponse.json({}, { status: 401 }))
const emptyList = () => http.get('/api/v1/documents', () => HttpResponse.json(page([])))

describe('session restore', () => {
  it('restores the session from the refresh cookie on load', async () => {
    server.use(http.post('/api/v1/auth/refresh', () => HttpResponse.json(authResponse())), emptyList())
    const { router } = renderApp('/documents')
    expect(await screen.findByRole('heading', { name: 'Documents' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/documents')
  })

  it('sends visitors without a session to the login page and back afterwards', async () => {
    server.use(noSession(), http.post('/api/v1/auth/login', () => HttpResponse.json(authResponse())), emptyList())
    const { router } = renderApp('/documents?page=0')

    expect(await screen.findByRole('heading', { name: 'Sign in to DocPilot' })).toBeInTheDocument()
    await userEvent.type(screen.getByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'a-long-password')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))

    await waitFor(() => expect(router.state.location.pathname).toBe('/documents'))
    expect(router.state.location.search).toBe('?page=0')
  })
})

describe('LoginPage', () => {
  it('validates before calling the API', async () => {
    server.use(noSession())
    renderApp('/login')
    await userEvent.click(await screen.findByRole('button', { name: 'Sign in' }))
    expect(await screen.findByText('Enter a valid email address')).toBeInTheDocument()
    expect(screen.getByText('Enter your password')).toBeInTheDocument()
  })

  it('shows one message for wrong credentials', async () => {
    server.use(
      noSession(),
      http.post('/api/v1/auth/login', () =>
        HttpResponse.json({ status: 401, error: 'Unauthorized', message: 'Invalid email or password' }, { status: 401 }),
      ),
    )
    renderApp('/login')
    await userEvent.type(await screen.findByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'wrong-password')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Incorrect email or password.')
  })

  it('reports rate limiting with the wait time', async () => {
    server.use(
      noSession(),
      http.post('/api/v1/auth/login', () =>
        HttpResponse.json({ message: 'Rate limit exceeded' }, { status: 429, headers: { 'Retry-After': '30' } }),
      ),
    )
    renderApp('/login')
    await userEvent.type(await screen.findByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'whatever-password')
    await userEvent.click(screen.getByRole('button', { name: 'Sign in' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('Try again in 30 s.')
  })
})

describe('RegisterPage', () => {
  it('applies the password policy and confirms the password', async () => {
    server.use(noSession())
    renderApp('/register')
    await userEvent.type(await screen.findByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'short')
    await userEvent.type(screen.getByLabelText('Confirm password'), 'different')
    await userEvent.click(screen.getByRole('button', { name: 'Create account' }))
    expect(await screen.findByText('At least 12 characters')).toBeInTheDocument()
    expect(screen.getByText('Passwords do not match')).toBeInTheDocument()
  })

  it('registers and continues to sign-in with the email filled in', async () => {
    let body: unknown
    server.use(
      noSession(),
      http.post('/api/v1/auth/register', async ({ request }) => {
        body = await request.json()
        return HttpResponse.json(user(), { status: 201 })
      }),
    )
    const { router } = renderApp('/register')
    await userEvent.type(await screen.findByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'a-long-password')
    await userEvent.type(screen.getByLabelText('Confirm password'), 'a-long-password')
    await userEvent.click(screen.getByRole('button', { name: 'Create account' }))

    await waitFor(() => expect(router.state.location.pathname).toBe('/login'))
    expect(body).toEqual({ email: 'ada@example.com', password: 'a-long-password', displayName: null })
    expect(screen.getByText('Account created. You can sign in now.')).toBeInTheDocument()
    expect(screen.getByLabelText('Email')).toHaveValue('ada@example.com')
  })

  it('explains a duplicate email', async () => {
    server.use(
      noSession(),
      http.post('/api/v1/auth/register', () => HttpResponse.json({ message: 'exists' }, { status: 409 })),
    )
    renderApp('/register')
    await userEvent.type(await screen.findByLabelText('Email'), 'ada@example.com')
    await userEvent.type(screen.getByLabelText('Password'), 'a-long-password')
    await userEvent.type(screen.getByLabelText('Confirm password'), 'a-long-password')
    await userEvent.click(screen.getByRole('button', { name: 'Create account' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('An account with this email already exists.')
  })
})

describe('sign out and roles', () => {
  it('signs out, clears the session and returns to the login page', async () => {
    let loggedOut = false
    server.use(
      emptyList(),
      http.post('/api/v1/auth/logout', () => {
        loggedOut = true
        return new HttpResponse(null, { status: 204 })
      }),
    )
    const { router } = renderApp('/documents', { session: session() })
    await userEvent.click(await screen.findByRole('button', { name: 'Sign out' }))
    await waitFor(() => expect(router.state.location.pathname).toBe('/login'))
    expect(loggedOut).toBe(true)
  })

  it('hides the admin area from regular users', async () => {
    server.use(emptyList())
    const { router } = renderApp('/admin/dlq', { session: session() })
    await waitFor(() => expect(router.state.location.pathname).toBe('/documents'))
    expect(screen.queryByRole('link', { name: 'Dead letters' })).not.toBeInTheDocument()
  })

  it('shows the admin area to administrators', async () => {
    server.use(emptyList(), http.get('/api/v1/admin/dlq/messages', () => HttpResponse.json([])))
    renderApp('/admin/dlq', { session: session('admin', { role: 'ADMIN', roles: ['USER', 'ADMIN'] }) })
    expect(await screen.findByRole('heading', { name: 'Dead letters' })).toBeInTheDocument()
    expect(await screen.findByText('Nothing here')).toBeInTheDocument()
  })
})
