# Frontend

_As of Phase 8 (2026-12-06; Phase 7 added sources, provenance and the AI usage page). Decisions: [ADR-0002](../adr/0002-frontend-react-vite.md), [ADR-0010](../adr/0010-web-app-stack-session-contract.md). Code: `web/`._

React 19 + TypeScript single-page app built with Vite. The API stays the single source of business rules; the app shows state and sends user decisions.

## Screens

| Route | Screen | Notes |
|---|---|---|
| `/login`, `/register` | Sign in, create account | Signed-in users are sent on to `/documents` (or the page they came from) |
| `/documents` | Document list + upload | Drag and drop or browse; PDF/DOCX/TXT ≤ 10 MB checked before upload; the server's 413/415/503 explained; list polls while something is being analysed |
| `/documents/:id` | Document | Status with live indicator (SSE); analysis (summary, category, key facts) with provenance (model, prompt version, strategy, tokens, cost); new draft (email or social post, tone, platform); drafts with edit-once, two-step approve, reject, retry after a generation failure, generated vs edited version, **Sources** (cited passages, verified or not found word for word), "Simulated delivery" label for the X simulator; activity timeline |
| `/admin/dlq` | Dead letters (ADMIN) | Inspect each DLQ topic, replay with confirmation |
| `/admin/ai-usage` | AI usage (ADMIN, loaded lazily) | Calls, tokens, cost and latency per operation and model; recent failed calls |
| anything else | Not found | Also shown for other users' documents (the API answers 404) |

## Flow

```mermaid
sequenceDiagram
    participant B as Browser (web app)
    participant N as nginx :4173 (or Vite :5173)
    participant A as docpilot-api
    B->>N: POST /api/v1/auth/refresh (cookie)  [page load]
    N->>A: proxied
    A-->>B: access token (memory) + rotated cookie
    B->>N: POST /api/v1/documents (multipart, Bearer)
    A-->>B: 201 UPLOADED
    B->>N: GET /api/v1/documents/{id}/events (fetch, Bearer)
    A-->>B: snapshot, then document.analyzed ...
    Note over B: invalidate queries → GET document, analysis, activities
    B->>N: POST /api/v1/documents/{id}/communications {SOCIAL}
    A-->>B: 202 REQUESTED
    A-->>B: (SSE) communication.generated → GET communications
    B->>N: PATCH (one edit), POST /approve (after confirmation)
    A-->>B: (SSE) communication.approved, communication.delivered
```

## Structure (`web/src`)

| Path | Contents |
|---|---|
| `api/schema.d.ts` | Generated from `web/openapi.json` (`npm run api:types`); never edited by hand |
| `api/session.ts` | In-memory session, refresh single-flight (per tab + Web Lock across tabs), login/register/logout, logout broadcast |
| `api/http.ts` | `authFetch` (token, refresh before expiry, one retry on 401) and the typed `openapi-fetch` client |
| `api/sse.ts` | fetch-based Server-Sent Events with header auth and back-off |
| `api/queries.ts` | TanStack Query keys, queries, mutations, `useDocumentEvents` |
| `auth/` | `AuthProvider` (restore on load), `useAuth`, route guards |
| `components/` | `ui.tsx` (buttons, fields, cards, alerts…), status badges, upload, communication card, analysis, timeline |
| `pages/` | One component per route |
| `test/` | MSW server, fixtures, render helpers |

## Working on it

```bash
cd web
nvm use               # Node 26 (.nvmrc)
npm ci
npm run dev           # http://localhost:5173, proxies /api to http://localhost:8080 (DOCPILOT_API_URL to change)
npm test              # Vitest: client logic, pages and components against a mocked API (MSW)
npm run lint && npm run typecheck
npm run build         # dist/
npm run e2e           # Playwright against a running stack (default http://localhost:4173)
```

The API must run for `npm run dev` (`make up-infra` + `./gradlew :apps:api:bootRun`, or the full Compose stack).

### When the API changes
1. `./gradlew :apps:api:test --tests '*OpenApiContractTest' -Ddocpilot.openapi.update=true` (rewrites `web/openapi.json`)
2. `cd web && npm run api:types`
3. Fix the TypeScript errors, commit the snapshot, the generated types and the code together.

Without step 1, `OpenApiContractTest` fails the API build. Nullable response fields are annotated with JSpecify `@Nullable` in the DTO records; everything else is generated as required.

## Rules
- Server data only through TanStack Query; no copies in component state except form drafts.
- Never put the access token in storage or URLs; never call `/auth/refresh` directly (use `refreshSession()`).
- Show the server's message for 4xx errors (`errorMessage()`); it is written to be safe for users.
- Every interactive element needs an accessible name; tests find elements by role and label.
