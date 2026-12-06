import createClient from 'openapi-fetch'
import { ApiError } from './errors'
import type { paths } from './schema'
import { getSession, needsRefresh, refreshSession, type Session } from './session'

/**
 * fetch with the access token. Refreshes first when the token is about to expire, and once more (then retries the
 * request once) when the API still answers 401, e.g. after the server restarted with a new key.
 *
 * The body is read once into memory so the retry can resend it (requests are small JSON or one ≤ 10 MB upload);
 * this avoids teeing streamed bodies with Request.clone().
 */
export async function authFetch(request: Request): Promise<Response> {
  const body = request.body ? await request.arrayBuffer() : undefined
  const send = (session: Session | null) => fetch(rebuild(request, body, session))

  let session = getSession()
  if (needsRefresh(session)) {
    session = await refreshSession()
  }
  const response = await send(session)
  if (response.status !== 401 || session === null) {
    return response
  }
  const renewed = await refreshSession()
  return renewed ? send(renewed) : response
}

function rebuild(request: Request, body: ArrayBuffer | undefined, session: Session | null): Request {
  const headers = new Headers(request.headers)
  if (session) {
    headers.set('Authorization', `Bearer ${session.accessToken}`)
  } else {
    headers.delete('Authorization')
  }
  return new Request(request.url, {
    method: request.method,
    headers,
    body,
    credentials: request.credentials,
    cache: request.cache,
    redirect: request.redirect,
    signal: request.signal,
  })
}

/** Typed client generated from the API's OpenAPI document (web/openapi.json → src/api/schema.d.ts). */
export const api = createClient<paths>({
  baseUrl: globalThis.location.origin,
  fetch: authFetch,
  credentials: 'same-origin',
})

interface FetchResult<T> {
  data?: T
  error?: unknown
  response: Response
}

/** Unwraps an openapi-fetch result: the data, or an {@link ApiError}. */
export async function unwrap<T>(result: Promise<FetchResult<T>>): Promise<T> {
  const { data, error, response } = await result
  if (error !== undefined || !response.ok) {
    throw ApiError.of(response, error)
  }
  return data as T
}
