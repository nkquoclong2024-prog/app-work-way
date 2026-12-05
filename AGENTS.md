# AGENTS.md

## Agent skills

### Issue tracker

Issues are tracked in GitHub Issues on phantatdung233/Wordway (via `gh`). See `docs/agents/issue-tracker.md`.

### Triage labels

Default five-role vocabulary: needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one root `GLOSSARY.md` + `docs/adr/`. See `docs/agents/domain.md`.

## Repository pointers

- **Verification & review**: Run `./scripts/check.sh` (or `pnpm check`) before finishing any code change; consult `CODING_STANDARDS.md` during `/code-review`.
- **Architecture & contracts**: Cross-stack schemas and OpenAPI specs live in `contracts/` (`ADR-0005`); KMP shared core (`mobile/shared`) owns domain logic and ViewModels behind `WordwayCore` (`ADR-0001`).
