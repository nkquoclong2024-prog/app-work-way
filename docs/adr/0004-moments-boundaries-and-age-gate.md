# Moments Social Boundaries, Symmetric Circle, and 16+ Age Gate

Social features in Wordway are strictly limited to Moments with no comments, follows, DMs, or leaderboards: `Circle` is a symmetric two-way friendship graph (capped around 20), `PublicMoment` only appears in opt-in Discover ranked strictly on-device, `ManualCard` cannot be published to Discover, and Accounts are restricted to learners aged 16+ with no child accounts.

## Considered Options

- **Asymmetric per-user circles (`circles` / `circle_members`)**: Allows one-way lists, but conflicts with Locket-like mutual sharing expectations and risks inconsistent two-way state.
- **Server-side personalized Discover ranking**: Produces broader global recommendations, but requires uploading the learner's Collection, Topics, and Level to the server, violating our local-first privacy boundary.
- **Family / child accounts with parental consent**: Broadens audience to children under 16, but triggers heavy legal and operational verification obligations under Vietnam Decree 13/2023.

## Consequences

- Server persistence models friendships symmetrically (`friendships` + `friend_invites`) rather than asymmetric per-account circle tables; removing or blocking a friend severs both sides atomically.
- Discover fetches paginated batches (e.g., 50 moderated PublicMoments filtered only by `targetLanguage`) and ranks them locally inside KMP `shared`; the learner's Collection never leaves the device.
- Non-friends can never push to a learner's home-screen widget; enabling Moments requires 16+ self-attestation (with local retry lockout) and Email OTP / Google / Apple authentication (no SMS OTP in `v1.0`).
