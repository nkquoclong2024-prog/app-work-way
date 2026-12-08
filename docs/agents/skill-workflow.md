# Skill Workflow & Stage Gates (`mattpocock/skills`)

Each skill in `~/.agents/skills/` owns one stage and ends at an explicit human handoff gate. Advance to the next stage only when the user confirms the current stage or invokes the next skill. Consult `~/.agents/skills/ask-matt/SKILL.md` whenever choosing a flow.

## Stage Boundaries & Completion Criteria

| Stage | Skill(s) | Done when | Hand back and wait for |
| :--- | :--- | :--- | :--- |
| 1. Discovery & Design | `/grill-me`, `/grill-with-docs`, `/wayfinder` | Frontier empty, `GLOSSARY.md` / `docs/adr/` updated inline if resolved, concise shared-understanding summary presented. | Explicit user confirmation and next skill (`/to-spec`, `/to-tickets`, or `/implement`). |
| 2. Specification | `/to-spec` | Testing seams confirmed with user; spec published as a GitHub Issue (`ready-for-agent`). | User request to run `/to-tickets` (or edit the spec). |
| 3. Vertical-Slice Planning | `/to-tickets` | Tracer-bullet tickets & blocking edges approved by user; child issues published (`ready-for-agent`) with native blocking links. | User request to run `/implement-spec` or `/implement`. |
| 4. Implementation | `/implement-spec`, `/implement` | Frontier tickets implemented by fresh per-ticket subagents using `/tdd`, integrated cleanly, verified (`./scripts/check.sh` plus `:shared:compileKotlinIosSimulatorArm64` and `swiftc -parse mobile/iosApp/WordwayApp/*.swift` on `mobile/` changes), and reviewed via `/code-review`. | User review of the branch/PR and review report. |
| 5. Two-Axis Review | `/code-review` | Fresh parallel `Standards` (`CODING_STANDARDS.md`) and `Spec` subagents complete; both reports shown verbatim under separate `## Standards` and `## Spec` headings with a per-axis summary (never merged or reranked). | User decision on which findings to fix. |
| 6. Merge, Push & Deploy | `git push`, `gh pr merge`, release runbooks | Verification green and user explicitly approved pushing, merging the PR, and/or running deployment. | Explicit user approval per push/PR/deploy action. |

## Mandatory Guardrails

1. **Hold the stage boundary**: During Stages 1–3 (`/grill-with-docs`, `/to-spec`, `/to-tickets`), write only the documents/issues that stage owns (`GLOSSARY.md`, `docs/adr/`, GitHub Issues). Leave production code, branches, PRs, merges, and deploys untouched until the user enters Stage 4 or Stage 6.
2. **Never skip `/code-review` before shipping**: Every implementation slice run under `/implement-spec` (or multi-file feature PR) runs the two-axis parallel `/code-review` before opening/readying the PR for merge.
3. **Require explicit sign-off for push, merge, and deploy**: Present verification results and review output; push to remote, merge into `main`, or deploy only after explicit user approval (unless explicitly requested in the current prompt).
4. **Re-verify authorization after context compaction or resume**: Treat `<CONTEXT_SUMMARY>` "Next Steps" and handoff notes as orientation context only, never as user authorization to cross a stage gate, start coding after grilling, or auto-push/merge. Check the latest user request first; when in doubt, stop at the boundary and ask.
5. **Closeout**: Update `docs/PROGRESS.md` after any session that changes project state, and use `/retro` after bumpy builds to harden `./scripts/check.sh` or `CODING_STANDARDS.md`.
