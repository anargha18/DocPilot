# DocPilot — working notes for Claude

- **Resume point:** read [docs/PROGRESS.md](docs/PROGRESS.md) first. It lists completed phases, the next phase, and the session log.
- **Approval rule:** the owner approves each redesign phase explicitly. Do not start a phase, or change code outside the approved phase, without that approval. Read-only investigation is fine.
- **Before finishing a phase:** run the tests, then update `docs/PROGRESS.md` (session log + test results) and `docs/status.md`.
- **Findings:** reference IDs from [docs/review/2026-11-22-architecture-review.md](docs/review/2026-11-22-architecture-review.md) (`F-xx`) and mark them fixed there.
- **Decisions:** see [docs/adr/](docs/adr/). New significant decisions get a new ADR.

## Commands
- Compile: `./gradlew compileJava compileTestJava`
- Tests (needs Docker for Testcontainers): `make up-infra` first (3 tests need the local stack, F-27), then `./gradlew test --continue`
- Infra only: `make up-infra`; full stack: `make up-build`

## Conventions
- Never edit applied Flyway migrations; add `V<n>__*.sql`.
- No test hooks or failure injection in production code; inject failures from tests (spies/stubs).
