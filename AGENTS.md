# AGENTS.md — Wordway

## Project Authority & Domain

- Read `PRD-WordWay.md` before planning, domain modeling, or coding Wordway (offline-first contextual mobile language learning: Vietnamese native language in v1.0, on-device LiteRT-LM Gemma 4 + stateless zero-retention Cloud + age-gated Moments).
- Use the exact English code/DB/contract identifiers and canonical Vietnamese UI terms defined in `GLOSSARY.md` (`Learner`, `Track`, `Level`, `Persona`, `Ask`, `AskSession`, `QueuedAsk`, `Scenario`, `Response`, `CardCandidate`, `Card`, `Term`, `Sense`, `ObjectSticker`, `ModelPack`, `ProcessingMode`, `Moment`, `Circle`, `Discover`, etc.); keep `ProcessingMode`/`processing_mode` as the sole `*Mode` identifier.
- Keep `GLOSSARY.md` a pure domain glossary, `docs/design/wordway-ui-kit.md` the single home for UI/UX tokens and layout rules, `contracts/` the canonical cross-stack JSON Schemas and OpenAPI specs (`ADR-0005`), and `docs/adr/` for architectural mechanisms (`ADR-0001`–`ADR-0008`).
- Read `docs/PROGRESS.md` for current delivery status, environment constraints, and next actions; update it at the end of any session that changes project state.
- Communicate with the user in Vietnamese (accurate diacritics). Keep code, SQL, and contract identifiers in English, and write `GLOSSARY.md` and `docs/adr/` in concise English paired with canonical Vietnamese terms.
- Direct user instructions and project specs (`PRD-WordWay.md`, `GLOSSARY.md`, `docs/design/wordway-ui-kit.md`, `docs/adr/`, `CODING_STANDARDS.md`) take precedence over general defaults. When two applicable mandatory rules conflict, or when `PRD-WordWay.md` conflicts with an ADR or coding standard, stop affected work, present the conflict clearly, and wait for the user's decision.

## Engineering Standards & Verification

Before coding or reviewing a slice, load every reference whose scope matches the work:

- **Every task**: `CODING_STANDARDS.md` (judgement-call review standards) and `./scripts/check.sh` (or `pnpm check`) before finishing any code change — enforces mobile Gradle lint/tests, server TS lint/typecheck/vitest, Python `ruff`/`mypy`/`pytest`, 13-enum parity, `GLOSSARY.md` bans, Seam 1 guardrails, and release readiness.
- **KMP shared core (`mobile/shared`)**: `WordwayCore` 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) behind `SliceInvalidator` (`ADR-0001`, `ADR-0002`, `ADR-0007`, `ADR-0008`).
- **Android (`mobile/androidApp`) & iOS (`mobile/iosApp`)**: Thin OS adapters and Compose / SwiftUI (iOS 17 `@Observable`) UI shells aligned with `docs/design/wordway-ui-kit.md`. Also verify `:shared:compileKotlinIosSimulatorArm64` and `swiftc -parse mobile/iosApp/WordwayApp/*.swift` on any `mobile/` change.
- **Cross-stack contracts, Server (`server/packages/*`) & Inference (`inference/`)**: `contracts/` (`ADR-0005`), stateless zero-retention Cloud (`ADR-0003`), Moments boundaries & stateless Postgres repository (`ADR-0004`, `ADR-0006`), and `@wordway/server-auth` PRD §5.4 RBAC.
- **Release & store compliance**: `docs/release/`.

When a standard or guardrail proves wrong, outdated, or missing for a real edge case, surface it to the user rather than deviating silently.

## Skills & Workflows (`~/.agents/skills/`)

Follow the Matt Pocock skills suite installed in `~/.agents/skills/` as the mandatory engineering workflow; consult `~/.agents/skills/ask-matt/SKILL.md` whenever choosing a flow and read each skill's `SKILL.md` before executing:

- **Planning & grilling**: `grill-me`, `grill-with-docs`, `grilling`, `to-spec`, `to-tickets`, `to-questionnaire`, `wayfinder`, `prototype`, `research`, `handoff`.
- **Domain & architecture**: `domain-modeling`, `codebase-design`, `improve-codebase-architecture`.
- **Execution & verification**: `tdd`, `implement`, `implement-spec`, `diagnosing-bugs`, `code-review`, `pr`, `triage`, `retro`, `wizard`, `writing-for-agents`.

## Agent skills

### Skill workflow & stage gates

Stop at every `mattpocock/skills` stage boundary (`/grill-with-docs` → `/to-spec` → `/to-tickets` → `/implement` or `/implement-spec` → `/code-review` → user-approved merge/push/deploy); read `docs/agents/skill-workflow.md` before invoking, transitioning between, or resuming any planning, implementation, review, merge, or deploy workflow.

### Issue tracker

Issues and specs live in this repo's GitHub Issues on `phantatdung233/Wordway`, managed with the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Uses the five canonical triage labels as-is: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one `GLOSSARY.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.
