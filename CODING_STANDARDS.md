# Coding Standards

Judgement-call standards enforced during `/code-review` across the Wordway monorepo. Mechanical rules (formatting, lint, enum parity, `GLOSSARY.md` bans, Seam 1 internal-call checks) are enforced deterministically by `./scripts/check.sh` and `scripts/check-domain-guardrails.py`—do not duplicate them here.

## Domain & Vocabulary
- **Speak `GLOSSARY.md` everywhere**: Use the canonical domain term in code, SQL, OpenAPI specs, and test names. Resolve ambiguous or new domain concepts in `GLOSSARY.md` before encoding them in types.
- **Respect ADRs**: Any deviation from `docs/adr/0001`–`0008` requires explicitly flagging the conflict and updating or superseding the ADR first.
- **Typed domain enums**: Reference canonical enums from `GlossaryTypes.kt` directly (or via `typealias` in `core`) rather than comparing `.name` strings or maintaining ad-hoc string-to-enum mappers.

## KMP Core (`mobile/shared`)
- **Test at Seam 1**: Drive behavioral tests through `WordwayCore`'s 5 public scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) against real in-memory SQLDelight SQLite, deterministic injected `Clock`, and lightweight fake OS ports (`Engine`, `ModelPackTransferPort`, `ModelPackStoragePort`, `NativeLiteRtRuntimePort`, `ObjectCutoutPort`). Assert observable outcomes and `StateFlow` slices rather than private helpers or mocked DAOs.
- **Scoped module parity & zero-cast KMP boundary**: Expose learner-facing domain operations directly on the owning `WordwayCore` module returning concrete non-generic sealed outcomes (no ViewModel proxy layer, no public generic `CoreResult<T>`) so Android (`Compose`) and iOS (`SwiftUI` `@Observable` + SKIE `onEnum`) stay thin, cast-free UI shells (`ADR-0001`, `ADR-0008`).
- **Language-aware text logic**: Pass `TargetLanguage` explicitly into any linguistic normalization, article stripping, or tokenization rule so English heuristics stay scoped to English and never corrupt French, Japanese, Korean, or Chinese terms.
- **Clock-rollback symmetry**: Guard every schedule-writing or `LearningDay`-writing path (including card edits that reset `Mastery`) through `StreakEngine`'s `highWaterUtcMs` monotonicity check.
- **Privacy & consent gates**: Verify active `ConsentType.CLOUD_PROCESSING` before any Cloud `Engine` dispatch, cancel all in-flight Cloud asks and pronunciation assessments on consent withdrawal (`EC-27`), and keep Offline Mode strictly free of silent Cloud calls.
- **Cohesive deep modules**: Keep each core module focused on one domain seam (`learner`, `modelPacks`, `ask`, `cards`, `moments`, `engine`) behind narrow OS I/O ports (`ADR-0008`). Maintain query locality via `SliceInvalidator` (`CountingSqlDriver` budgets) so hot mutations and 350ms telemetry ticks never trigger full-state SQLite reloads.

## Cross-Stack Contracts (`contracts/`, `server/`, `inference/`)
- **Contract-first changes**: Update canonical JSON Schemas, OpenAPI 3.1 specs, and both valid and invalid golden fixtures in `contracts/` alongside any wire-format change (`ADR-0005`), keeping Kotlin, TypeScript, and Python validation aligned in the same pull request.
- **Stateless zero-retention backend**: Cloud API and Python inference handlers keep learner photos and audio strictly in memory for the single request and never persist media to disk or logs (`ADR-0003`).
