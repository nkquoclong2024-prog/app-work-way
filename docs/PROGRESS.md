# Wordway Delivery Progress

Current repository delivery status, recent milestones, open blockers, and next actions. Update at the end of any session that changes project state.

## Current State

- **Active branch**: `m10/production-hardening` (local commits ahead of remote; not pushed).
- **Latest verification**: `./scripts/check.sh` (all 4 stages: Mobile Gradle, Server TS, Python Inference, Domain Guardrails & Release Readiness), `:shared:compileKotlinIosSimulatorArm64`, and `swiftc -parse mobile/iosApp/WordwayApp/*.swift` all **PASS**.

## Completed Milestones

- **M1–M10 Core & Production Hardening**: Offline-first KMP shared engine (`WordwayCore`), Android Compose & iOS SwiftUI apps, LiteRT-LM on-device Gemma 4 streaming, MagicTouch / Vision die-cut `ObjectSticker` cutout with thinking state, Cloud/Moments/Admin-Web TypeScript services, Python inference worker, cross-stack `contracts/` parity, and release readiness docs (`docs/release/`).
- **Architecture Deepening (all 6 candidates landed on `m10/production-hardening`)**:
  - Domain prerequisites (`24866ac`): added `AskSession`, `ObjectSticker`, `ModelPack` to `GLOSSARY.md` and recorded `ADR-0008`.
  - Candidate 6 (`d8734ad`): unified OIDC/JWKS + strict PRD §5.4 RBAC into `@wordway/server-auth`.
  - Candidate 5 (`af871b2`): refactored `@wordway/moments` to stateless repository-backed persistence (`ADR-0006`).
  - Candidate 1 (`1d6f635`): built deep KMP `AskSession` module across Android and iOS.
  - Candidate 3 (`1eaf6d5`): deleted `WordwayViewModel` / `WordwayUiState` / public `CoreResult<T>`, scoped `WordwayCore` into 5 domain modules behind topological `SliceInvalidator` (`O(1)` <= 12 cold-start SQLite reads), upgraded iOS target to 17.0 (`@Observable WordwayStore`).
  - Candidate 2 (`1aaa7b8`): inverted & deepened `ModelPacksModule` per `ADR-0008` (HTTP Range 200/206/416, 8-hop RFC 3986 redirects, two-cadence 350ms RAM vs 2 MB SQLite persistence, crash-window reconciliation, auto `DeviceTier` calibration) above thin Android/iOS OS I/O adapters.
  - Candidate 4 (`5f59dd7`): pulled 8-step LiteRT-LM orchestration into KMP `LiteRtOnDeviceInferencePort` (unified `BatterySaver` 384/448 px vision sizing, `ADR-0007` audio gating, `RuntimeFallback` propagation, canonical benchmark TPS) above 5-method `NativeLiteRtRuntimePort` + `ImageResizerPort`.

## Open Items & Environment Constraints

- **Full Xcode iOS build**: Current host only has Apple CommandLineTools (`xcode-select` has no full Xcode / `xcodegen`), so `WordwayShared.xcframework` + `xcodebuild` must be verified on a macOS host with full Xcode installed.
- **Branch integration**: Run `/code-review` over `m10/production-hardening` and obtain explicit user approval before pushing or opening a PR (`/pr`).
