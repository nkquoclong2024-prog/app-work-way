# Accountless Stateless Cloud Mode Secured by Mandatory App Attestation

Cloud Mode never requires a Wordway Account and never stores learner media or conversation history on the server; instead, every `/api/cloud/v1` request requires platform App Attestation (Android Play Integrity API / iOS App Attest) bound to an anonymous `X-Device-Id`, and the client resends short-lived session context (including the original photo for visual follow-ups) on each turn.

## Considered Options

- **Require login for Cloud Mode**: Simplifies quota enforcement and abuse prevention, but violates the core rule that learning never requires an account and creates Decree 13/2023 age-gating friction for learners on low-end phones.
- **UUID-only `X-Device-Id` without attestation**: Trivial to bypass via scripts or app reinstalls, exposing GPU infrastructure to unbounded abuse.
- **Server-side session storage for follow-up asks and Scenarios**: Saves client uplink bandwidth on follow-ups, but requires persisting learner photos and transcripts on the server, contradicting our zero-retention privacy commitment.

## Consequences

- Cloud inference workers remain strictly stateless and delete all audio and images immediately after responding.
- Visual follow-up questions (`F-13`) re-upload the compressed session photo alongside a bounded text history (up to 3 follow-up turns on a photo, 8–10 turns in curated Scenarios); the consent screen (`F-34`) discloses this explicitly.
- Unattested clients, rooted/tampered binaries, and automated scripts are rejected at the API gateway before reaching GPU queues.
