# AGENTS.md

## Agent skills

Follow the Matt Pocock skills suite (`~/.agents/skills/`) as the default engineering workflow. Consult `~/.agents/skills/ask-matt/SKILL.md` whenever choosing a flow, and read the relevant `SKILL.md` before executing:

- **Feature / idea**: Start with `grill-with-docs` (`wayfinder` for multi-session foggy work) → `to-spec` → `to-tickets` → `implement` / `implement-spec`.
- **Coding & review**: Build behaviour test-first with `tdd`; finish branches/diffs with two-axis `code-review` (Standards + Spec) and `pr` for PR bodies.
- **Debugging**: Lock a tight red reproduction loop with `diagnosing-bugs` before fixing.
- **Architecture & domain**: Use `codebase-design` / `improve-codebase-architecture` for seams and `domain-modeling` for `GLOSSARY.md` and ADRs.
- **Agent docs & feedback**: Edit skills/`AGENTS.md` with `writing-for-agents`; run `retro` after builds to improve repo checks and pointers.

### Issue tracker

Issues are tracked in GitHub Issues on phantatdung233/Wordway (via `gh`). See `docs/agents/issue-tracker.md`.

### Triage labels

Default five-role vocabulary: needs-triage, needs-info, ready-for-agent, ready-for-human, wontfix. See `docs/agents/triage-labels.md`.

### Domain docs

Single-context: one root `GLOSSARY.md` + `docs/adr/`. See `docs/agents/domain.md`.

## Repository pointers

- **Verification & review**: Run `./scripts/check.sh` (or `pnpm check`) before finishing any code change; consult `CODING_STANDARDS.md` during `/code-review`.
- **Architecture & contracts**: Cross-stack schemas and OpenAPI specs live in `contracts/` (`ADR-0005`); KMP shared core (`mobile/shared`) owns domain logic behind `WordwayCore`'s 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) (`ADR-0001`, `ADR-0008`).
