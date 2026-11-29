# ADR-0003: Authentication with an own users table + JWT

- **Status:** Accepted (2026-11-29)
- **Deciders:** project owner

## Context
Users are hard-coded in memory with the password "password", there is no data ownership, and the JWT secret is committed (finding F-11).

## Decision
- `users` table (email, BCrypt/Argon2 password hash, role, timestamps), managed by Flyway.
- Short-lived JWT access tokens plus refresh tokens (rotation, revocable; stored server-side as hashes).
- Every document/communication gets an `owner_id`; all reads and writes are checked against the caller.
- Secrets come from the environment or Kubernetes secrets, never from committed files.

Keycloak was considered and rejected for now: more moving parts than this project needs.

## Consequences
- The team owns password storage and token rotation code, so it needs focused tests.
- Clear interview story on authN vs authZ and object-level authorization (IDOR prevention).
