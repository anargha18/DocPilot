# ADR-0005: Upgrade to Spring Boot 4 early

- **Status:** Accepted (2026-11-29)
- **Deciders:** project owner

## Context
The project runs Spring Boot 3.3.4 (out of open-source support), Java 21 and Spring AI 1.0.0 (finding F-23). The redesign phases will touch most files.

## Decision
Do the platform upgrade as **Phase 1**, before the bug fixes and redesign: Java 25 LTS, Spring Boot 4.x, a Spring AI release compatible with Boot 4, current Gradle, and pinned infrastructure images. Exact versions are verified at the start of Phase 1.

## Consequences
- All later work is written once against the new APIs instead of being migrated afterwards.
- The upgrade happens on the existing (imperfect) code, so the current test suite is the safety net; it must be green before and after.
- Larger first change set; it is kept separate from behavioural fixes so regressions are easy to attribute.
