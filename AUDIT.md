# Wordway Codebase Audit Scorecard

Tracks repo-wide audit trends per `.agents/rules/audit.md` and `.agents/skills/codebase-audit/SKILL.md` §6. Append one row per full or release-scoped audit run; the trend is the deliverable.

## Scorecard

| Date | Commit | Scope | Files Audited | `risk` | `rule` | `dead-code` | `slop` | `test` | `config-drift` | `comment` | `suppression` | `library` | `ownership` | Total (C/H/M/L) |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 2026-12-08 | `9da9c31` | Full repo (`m10/production-hardening`, 6 slices) | 385 | 99 | 56 | 35 | 39 | 28 | 16 | 20 | 5 | 1 | 1 | 300 (12/80/129/79) |

### Baseline Notes (`2026-12-08`, `9da9c31`)

- **Coverage**: 385 first-party files across KMP shared core (`mobile/shared`), Android (`mobile/androidApp`), iOS (`mobile/iosApp`), TypeScript server (`server/packages/*`), Python inference (`inference/`), `contracts/`, `infra/`, `scripts/`, CI, and project docs (`187` clean, `198` with findings, `7` missing repo/CI artifacts).
- **Zero-finding checks**: 0 secrets in tree, 0 high/critical `pnpm audit` CVEs, 0 `no-trigger` `ponytail:` markers, 0 media disk writes in Cloud/Python (`ADR-0003`).
- **Remediation program**: Umbrella Spec `#81` executes Waves 1–3 plus CI/Governance (`#82`–`#91`) addressing all `critical` findings, production/security/store blockers, dead code, stale docs, and supply-chain guardrails. Monolith decomposition (`max-lines: 300` burndown across TS/KMP/Swift/Python) is tracked in a dedicated follow-up spec.

## Cadence & Post-Hardening Verification

- **Quarterly**: Full repo audit across all 6 slices (KMP core, KMP tests, Android/iOS + store metadata, TS server + contracts, Python inference, CI/Infra/Scripts/Docs); append a new scorecard row.
- **Weekly / Pre-release**: Scoped slice audit over paths changed since the last release tag, verifying zero regressions in `critical`/`high` categories, `0 no-trigger` `ponytail:` debt, and clean `./scripts/check.sh` + iOS KMP/Swift checks.
- **Next scheduled row**: Post-hardening verification pass after Umbrella Spec `#81` (`#82`–`#91`) merges to `main`.
