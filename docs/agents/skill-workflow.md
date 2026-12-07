# Skill Workflow & Stage Gates

Procedure for running `mattpocock/skills` (`~/.agents/skills/`) in Wordway. Read the target skill's `SKILL.md` before executing any stage, and consult `~/.agents/skills/ask-matt/SKILL.md` whenever choosing a flow.

## Main flow & hard stage gates

```
/grill-with-docs  →  /to-spec  →  /to-tickets  →  /implement (or /implement-spec)  →  /code-review  →  merge / push / deploy
```

**Stop at every stage boundary** and wait for explicit user approval before advancing to the next stage:

1. **Grilling (`/grill-with-docs` or `/wayfinder`)**:
   - Resolve product and domain decisions with the user; update `GLOSSARY.md` and `docs/adr/` when terms or hard-to-reverse architectural choices settle (`/domain-modeling`).
   - Use `/wayfinder` instead of `/grill-with-docs` only for multi-session foggy efforts that cannot fit in one context window.
   - **Gate**: Confirm all open questions are settled before writing a spec.
2. **Specification (`/to-spec`)**:
   - Turn settled decisions into a buildable spec (preserving `GLOSSARY.md` terms and `ADR-0001`–`ADR-0008` boundaries).
   - **Gate**: Wait for explicit user approval of the spec before slicing into tickets.
3. **Ticketing (`/to-tickets`)**:
   - Slice the approved spec into vertical tracer-bullet GitHub Issues with explicit blocking edges (`docs/agents/issue-tracker.md`).
   - **Gate**: Wait for user confirmation of the ticket graph before starting implementation.
4. **Implementation (`/implement` or `/implement-spec`)**:
   - Drive behaviour test-first with `/tdd` (red → green → refactor) at Seam 1 (`WordwayCore` scoped modules, stateless server repositories, or contract boundaries).
   - Keep `contracts/` schemas and golden fixtures aligned in the same slice (`ADR-0005`).
   - Run `./scripts/check.sh` (plus `:shared:compileKotlinIosSimulatorArm64` and `swiftc -parse mobile/iosApp/WordwayApp/*.swift` when touching `mobile/`).
   - **Gate**: Wait for green verification before entering review.
5. **Review (`/code-review`)**:
   - Run the two-axis review (Standards against `CODING_STANDARDS.md` + Spec against the originating issue/spec) in parallel before reporting done.
   - Use `/pr` when drafting a pull request body.
   - **Gate**: Present review findings and verification output; wait for explicit user approval before merging, pushing (`git push`), or deploying.
6. **Closeout (`/retro` & `docs/PROGRESS.md`)**:
   - Update `docs/PROGRESS.md` at the end of any session that changes project state.
   - Run `/retro` after significant or bumpy builds to convert recurring mistakes into deterministic checks (`scripts/check.sh`, `scripts/check-domain-guardrails.py`) or `CODING_STANDARDS.md` rules.

## On-ramps & standalone triggers

- **Hard bugs / regressions**: Run `/diagnosing-bugs` — lock a tight red reproduction loop before theorising or editing production code.
- **Incoming raw issues**: Run `/triage` using the 5 labels in `docs/agents/triage-labels.md` (skip `/triage` for tickets produced by `/to-tickets`).
- **Architecture upkeep**: Run `/improve-codebase-architecture` paired with `/codebase-design`; wait for user approval on the deepening blueprint before editing code.
- **Human-only steps** (credentials, CI secrets, store consoles, infra cutovers): Run `/wizard`.
- **Editing agent docs or skills**: Follow `/writing-for-agents`.

## Context hygiene

- Keep `/grill-with-docs` → `/to-spec` → `/to-tickets` in one continuous context window when under the smart zone (~150k tokens); `/compact` at a phase boundary if context grows heavy.
- Start each `/implement` ticket fresh or hand off cleanly with `/handoff` when switching sessions, directories, or harnesses.
