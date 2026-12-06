# ADR-0004: Stay on OpenAI, accessed through Spring AI

- **Status:** Accepted (2026-11-29)
- **Deciders:** project owner

## Context
The code uses Spring AI's `ChatClient` and `EmbeddingModel` with the OpenAI starter, plus deterministic mock models for offline runs.

## Decision
Keep OpenAI as the LLM and embedding provider. Application code depends only on Spring AI abstractions, so the provider stays swappable by configuration. The mock models stay available for local development and tests through a dedicated profile.

## Consequences
- Embedding dimension (1536) remains tied to the chosen OpenAI embedding model; it will be configured in one place (Phase 7).
- Model name, prompt version and token usage will be recorded per call (Phase 7).
