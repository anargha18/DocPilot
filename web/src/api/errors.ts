import type { ErrorResponse } from './types'

/** A non-2xx API response, with the server's safe message (GlobalExceptionHandler) when there is one. */
export class ApiError extends Error {
  readonly status: number
  readonly error: string
  /** Seconds to wait, from Retry-After on 429 responses. */
  readonly retryAfter: number | null

  constructor(status: number, body?: Partial<ErrorResponse> | null, retryAfter: number | null = null) {
    super(body?.message ?? defaultMessage(status))
    this.name = 'ApiError'
    this.status = status
    this.error = body?.error ?? String(status)
    this.retryAfter = retryAfter
  }

  /** From a response whose body has not been read yet. */
  static async fromResponse(response: Response): Promise<ApiError> {
    const body: unknown = await response.json().catch(() => null)
    return ApiError.of(response, body)
  }

  /** From a response and its already-parsed body (openapi-fetch reads error bodies itself). */
  static of(response: Response, body: unknown): ApiError {
    const retryAfter = Number(response.headers.get('Retry-After'))
    const errorBody = typeof body === 'object' && body !== null ? (body as Partial<ErrorResponse>) : null
    return new ApiError(response.status, errorBody, Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter : null)
  }
}

function defaultMessage(status: number): string {
  if (status === 401) return 'Your session has expired. Please sign in again.'
  if (status === 403) return 'You do not have permission to do that.'
  if (status === 404) return 'Not found.'
  if (status === 429) return 'Too many requests. Please wait a moment.'
  if (status >= 500) return 'The server had a problem. Please try again.'
  return `Request failed (${status})`
}

/** A message that is safe and useful to show for any thrown value. */
export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) {
    if (error.status === 429 && error.retryAfter) {
      return `Too many requests. Try again in ${error.retryAfter} s.`
    }
    return error.message
  }
  if (error instanceof TypeError) {
    return 'Cannot reach the server. Check your connection.'
  }
  return 'Something went wrong.'
}

export function isNotFound(error: unknown): boolean {
  return error instanceof ApiError && error.status === 404
}
