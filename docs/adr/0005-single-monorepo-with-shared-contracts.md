# Single Monorepo with Shared API and Schema Contracts

All Wordway components—KMP shared module, native Android and iOS apps (`mobile/`), TypeScript Modular Monolith backend and minimal Admin/Moderation web UI (`server/`), Python GPU inference workers (`inference/`), and documentation (`PRD-WordWay.md`, `GLOSSARY.md`, `docs/adr/`)—live in a single monorepo anchored by a shared `contracts/` directory containing canonical OpenAPI specs and JSON Schemas (`Response`, `CardCandidate`, `PronunciationAssessment`).

## Considered Options

- **Separate repositories per stack (mobile, backend, inference)**: Cleaner language-specific CI templates, but makes cross-stack contract changes (`F-08`, `F-10`, `F-62`) slow and error-prone across KMP, TypeScript, and Python.

## Consequences

- Every change to response schemas or REST/SSE endpoints updates `contracts/` and runs cross-stack contract verification in a single pull request.
- Offline (`LocalEngine`), Cloud (`CloudEngine`), TypeScript backend, and Python GPU workers are validated against the exact same schema definitions on CI.
