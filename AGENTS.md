# AGENTS.md — Wordway

## Project Authority & Domain

- Read `PRD-WordWay.md` before planning, domain modeling, or coding Wordway (offline-first contextual mobile language learning: Vietnamese native language in v1.0, on-device LiteRT-LM Gemma 4 + stateless zero-retention Cloud + age-gated Moments).
- Use the exact English code/DB/contract identifiers and canonical Vietnamese UI terms defined in `GLOSSARY.md` (`Learner`, `Track`, `Level`, `Persona`, `Ask`, `AskSession`, `QueuedAsk`, `Scenario`, `Response`, `CardCandidate`, `Card`, `Term`, `Sense`, `ObjectSticker`, `ModelPack`, `ProcessingMode`, `Moment`, `Circle`, `Discover`, etc.); keep `ProcessingMode`/`processing_mode` as the sole `*Mode` identifier.
- Keep `GLOSSARY.md` a pure domain glossary, `docs/design/wordway-ui-kit.md` the single home for UI/UX tokens and layout rules, `contracts/` the canonical cross-stack JSON Schemas and OpenAPI specs (`ADR-0005`), and `docs/adr/` for architectural mechanisms (`ADR-0001`–`ADR-0008`).
- Read `docs/PROGRESS.md` for current delivery status, environment constraints, and next actions; update it at the end of any session that changes project state.
- Communicate with the user in Vietnamese (accurate diacritics), overriding `.agents/rules/general.md` #2 (ASD-STE100). Keep code, SQL, and contract identifiers in English, and write `GLOSSARY.md` and `docs/adr/` in concise English paired with canonical Vietnamese terms.
- Direct user instructions and project specs (`PRD-WordWay.md`, `GLOSSARY.md`, `docs/design/wordway-ui-kit.md`, `docs/adr/`, `CODING_STANDARDS.md`) take precedence over general team baselines. When two applicable mandatory rules conflict, or when `PRD-WordWay.md` conflicts with a team rule, stop affected work, present the conflict clearly, and wait for the user's decision.

## Engineering Rules (`The-Resonance-Team/skills`) & Verification

All 23 team rule modules live in `.agents/rules/*.md`. Cross-references written as `rules/<name>.md` resolve to `.agents/rules/<name>.md`.

Before coding or reviewing a slice, load every module and project reference whose scope matches the work:

- **Every task**: `.agents/rules/general.md` (`always_on`), `CODING_STANDARDS.md`, and `./scripts/check.sh` (or `pnpm check`) before finishing any code change — enforces mobile Gradle lint/tests (failing closed when `CI=true` lacks `ANDROID_HOME`/`ANDROID_SDK_ROOT`), server TS ESLint (`--max-warnings=0`) + typecheck + Vitest, Python root `ruff.toml` (`ruff format --check` + `ruff check`) + `mypy` + `pytest`, 13-enum parity, `GLOSSARY.md` bans (including iOS Swift), Seam 1 guardrails, and release readiness.
- **Approved Wordway stack overrides on `The-Resonance-Team` baselines**:
  - **`pnpm@12.14.0` (overriding `.agents/rules/general.md` #18 `pnpm@12.3.1`)**: pinned identically in root `package.json` and `server/package.json`; CI provisions pnpm + Node via `pnpm/setup@v2` reading `packageManager`, and `server/pnpm-workspace.yaml` enforces `strictDepBuilds: false`, `minimumReleaseAge: 10080`, and `minimumReleaseAgeExcludePrune: true`.
  - **Node 22 LTS (overriding `node@26` in `.agents/rules/github-actions.md` #1, `.agents/rules/github-supply-chain.md` #3, `.agents/rules/github-vps-deploy.md` #10)**: server workspace targets `node >= 22.0.0`, CI runs `runtime: node@22`, and `infra/docker/server.Dockerfile` builds on `node:22-slim`.
  - **Design authority (`docs/design/wordway-ui-kit.md` overriding root `DESIGN.md` in `.agents/rules/general.md` #3 & `.agents/rules/frontend.md` #21)**: `docs/design/wordway-ui-kit.md` is the single UI/UX token, geometry, and component authority across Android Compose and iOS SwiftUI.
  - **Node ESM + ESLint + Vitest + `tsx` (overriding `.agents/rules/general.md` #11, oxfmt/oxlint sections of `.agents/rules/linting.md`, and compiled `dist/` in `.agents/rules/github-vps-deploy.md` #10)**: `server/packages/*` runs Node ESM (`NodeNext` requires `.js` relative import specifiers) with ESLint (`--max-warnings=0`, `separate-type-imports`, `no-import-type-side-effects`, `no-console` warn, `no-debugger`, `^_` unused vars) + Vitest, and executes TS sources via `tsx` (`noEmit: true`) inside `infra/docker/server.Dockerfile` until a dedicated emit pass is warranted.
  - **Timezones & date boundaries (`.agents/rules/general.md` #9)**: Cloud daily quota rollover remains anchored to UTC per the OpenAPI `resets_at_utc` contract (`contracts/openapi/cloud-v1.yaml`), while server calendar-day calculations (`moments` `date_of_birth` formatting and `admin-web` default dates) strictly use `date-fns` + `@date-fns/tz` (`Asia/Ho_Chi_Minh`); KMP mobile uses injected `Clock` + `LocalDateCodec`.
  - **Deferred CodeQL (overriding `.agents/rules/github-supply-chain.md` #1)**: CodeQL SARIF upload is intentionally omitted until GitHub Advanced Security (GHAS) entitlement is confirmed on the private repository.
  - **Deferred `max-lines: 300` burndown (overriding `.agents/rules/linting.md` #9 & `.agents/rules/frontend.md` #8)**: ESLint leaves `max-lines` disabled until the dedicated monolith-split follow-up spec decomposes large legacy modules across TS, KMP, Swift, and Python.
- **TypeScript server packages (`server/packages/*`)**: `.agents/rules/libraries.md`, `.agents/rules/linting.md`, `.agents/rules/fixtures.md`, `contracts/` (`ADR-0005`), stateless zero-retention Cloud (`ADR-0003`), Moments stateless Postgres repository (`ADR-0004`, `ADR-0006`), and `@wordway/server-auth` PRD §5.4 RBAC.
- **KMP shared core (`mobile/shared`) & Mobile apps (`mobile/androidApp`, `mobile/iosApp`)**: `WordwayCore` 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) behind `SliceInvalidator` (`ADR-0001`, `ADR-0002`, `ADR-0007`, `ADR-0008`), thin OS adapters + Compose / SwiftUI (iOS 17 `@Observable`) UI shells aligned with `docs/design/wordway-ui-kit.md`, and `.agents/rules/mobile-store-submission.md` paired with `docs/release/`. Verify `:shared:compileKotlinIosSimulatorArm64` and `swiftc -parse mobile/iosApp/WordwayApp/*.swift` on any `mobile/` change.
- **Web admin UI / QA (`server/packages/admin-web`)**: `.agents/rules/frontend.md`, `.agents/rules/real-user-qa.md` (when touching browser UI).
- **Audits, Tests & Delivery**: `.agents/rules/audit.md`, `.agents/rules/test-audit.md`, `.agents/rules/issues.md`, `.agents/rules/github-actions.md`, `.agents/rules/github-supply-chain.md`, `.agents/rules/github-releases.md`, `.agents/rules/github-vps-deploy.md`, `.agents/rules/dependabot.md`.
- **Surface-gated modules (skip unless that surface exists in this repo)**: `.agents/rules/nestjs.md` (NestJS API), `.agents/rules/nestjs-ai.md` (`@nestjs/ai`), `.agents/rules/prisma.md` (Prisma 7 ORM), `.agents/rules/upload.md` (`@nestjs/storage`), `.agents/rules/i18n.md` (multi-locale UI catalogs — v1.0 native UI is locked to Vietnamese), `.agents/rules/miniapp.md` (Zalo Mini App), `.agents/rules/qa.md` (Next.js screenshot harness), `.agents/rules/e2e-testing.md` (Playwright E2E).

When a rule proves wrong, outdated, or missing for a real edge case, surface it to the user rather than deviating silently.

## Skills & Workflows

- **`mattpocock/skills` (`~/.agents/skills/`, 27 global skills)**: Mandatory engineering workflow — consult `~/.agents/skills/ask-matt/SKILL.md` whenever choosing a flow and read each skill's `SKILL.md` before executing: planning & grilling (`grill-me`, `grill-with-docs`, `grilling`, `to-spec`, `to-tickets`, `to-questionnaire`, `wayfinder`, `prototype`, `research`, `handoff`), domain & architecture (`domain-modeling`, `codebase-design`, `improve-codebase-architecture`), execution & verification (`tdd`, `implement`, `implement-spec`, `diagnosing-bugs`, `code-review`, `pr`, `triage`, `retro`, `wizard`, `writing-for-agents`).
- **`The-Resonance-Team/skills` (`.agents/skills/`, 8 project-scoped skills — 2 hashed in `skills-lock.json`: `delete-comment`, `pr-analysis`; 6 installed alongside from `The-Resonance-Team/skills@c907c256937bf4d572f95931583c93d1f2ec0ef8`)**: `codebase-audit`, `themed-codebase-audit`, `lint-burndown`, `qa`, `claude-design-prompting`, `claude-design-to-nextjs`, `pr-analysis`, and `delete-comment`. Cross-references written as `workflows/<name>.md` inside `.agents/rules/*.md` resolve to `.agents/skills/<name>/SKILL.md`.

## Agent skills

### Skill workflow & stage gates

Stop at every `mattpocock/skills` stage boundary (`/grill-with-docs` → `/to-spec` → `/to-tickets` → `/implement` or `/implement-spec` → `/code-review` → user-approved push/merge/deploy); read `docs/agents/skill-workflow.md` before invoking, transitioning between, or resuming any planning, implementation, review, merge, or deploy workflow.

### Issue tracker

Issues and specs live in this repo's GitHub Issues on `phantatdung233/Wordway`, managed with the `gh` CLI. See `docs/agents/issue-tracker.md`.

### Triage labels

Uses the five canonical triage labels as-is: `needs-triage`, `needs-info`, `ready-for-agent`, `ready-for-human`, `wontfix`. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one `GLOSSARY.md` and `docs/adr/` at the repo root. See `docs/agents/domain.md`.
