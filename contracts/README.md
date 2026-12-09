# Wordway Shared Contracts

Canonical cross-stack schemas, OpenAPI 3.1 API contracts, and golden validation fixtures (ADR-0005) verified simultaneously across all three Wordway stacks:

- `mobile/shared` (`com.wordway.shared.contracts` via `kotlinx.serialization`)
- `server/packages/contracts` (`@wordway/contracts` via `ajv` Draft 2020-12 & `@scalar/openapi-parser`)
- `inference/` (`wordway_inference.contracts` via `jsonschema` Draft 2020-12, strict `pydantic` v2 & `openapi-spec-validator`)

## Layout

- `schemas/` — Canonical JSON Schemas (Draft 2020-12) strictly aligned with `GLOSSARY.md`:
  - `response.schema.json` — `F-08` language-tagged bilingual `Response` segments for streaming multi-voice TTS playback.
  - `card-candidate.schema.json` — `F-10` structured `CardCandidate` extraction payload (`term`, normalized `canonical_term`, `part_of_speech`, `sense`, `phonetic`, bilingual `example`, `topic`, CEFR `difficulty` `A1`–`C2`).
  - `pronunciation-assessment.schema.json` — `F-62` phoneme-level `PronunciationAssessment` (`overall`, `band` `GOOD`/`CLOSE`/`NEEDS_PRACTICE`, `confidence`, `model_version`, `words`, `phonemes`, error types `omission`/`substitution`/`insertion`), strictly decoupled from ASR.
- `openapi/` — Canonical OpenAPI 3.1 specifications:
  - `cloud-v1.yaml` — `/api/cloud/v1` accountless stateless Cloud API (`ADR-0003`: `X-Device-Id`, `X-App-Version`, `X-App-Attestation`, `Idempotency-Key`, `GET /config`, SSE `POST /asks`, `DELETE /asks/{askId}`, `POST /pronunciation-assessments`, `POST /feedback`, and `ADMIN` `/admin/config` & `/admin/metrics`).
  - `moments-v1.yaml` — `/api/moments/v1` Moments & Discover API (`ADR-0004`, `ADR-0012`: unified find-or-create Email OTP/Google/Apple auth, symmetric `/friends/*` capped at 20, square-photo-only `/media/uploads`, `ManualCard`-excluded `PUBLIC` moments, 50-item cursor `GET /discover`, and `MODERATOR` endpoints).
- `fixtures/` — Shared golden valid and negative (`invalid`) JSON payloads for `response`, `card-candidate`, and `pronunciation-assessment`.

## Verification

Run the root monorepo verification command to execute all three cross-stack contract suites together:

```bash
./scripts/check.sh
```
