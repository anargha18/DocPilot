# ADR-0002: Frontend with React + Vite

- **Status:** Accepted (2026-11-29)
- **Deciders:** project owner

## Context
There is no UI. The backend is Spring Boot with a REST API and OpenAPI spec; server-side rendering is not needed.

## Decision
A single-page app in `web/`: React + TypeScript + Vite.
Planned supporting libraries (to be confirmed at Phase 6 against then-current versions): TanStack Query (server state), React Router, Tailwind CSS + shadcn/ui, react-hook-form + Zod, a typed API client generated from the backend OpenAPI spec, Server-Sent Events for live pipeline status.

## Consequences
- Simple deploy (static files behind Nginx or the API's static-resource handler).
- No second server runtime (unlike Next.js), so the backend stays the single source of business logic.
