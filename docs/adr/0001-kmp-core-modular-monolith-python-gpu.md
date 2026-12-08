# KMP Shared Core, TypeScript Modular Monolith, and Python GPU Workers

We split Wordway across three boundaries: a Kotlin Multiplatform (KMP) shared module with parallel native UIs (Jetpack Compose on Android, SwiftUI on iOS), a TypeScript Modular Monolith backend (`Cloud` and `Moments` plus a minimal internal Admin/Moderation web UI), and isolated Python GPU inference workers behind an internal queue.

## Considered Options

- **Flutter / Compose Multiplatform for all UI**: Faster for a tiny team, but weaker fit for camera-first UX, native audio streaming, home-screen widgets (Android App Widget / iOS WidgetKit), and platform AI SDKs.
- **Separate Android and iOS codebases**: Duplicates non-trivial domain logic (Card dedup, FSRS-5 review scheduling, Streak timezone handling, on-device Discover ranking, Cloud queue) and risks behavioral drift.
- **Microservices from day one**: Unnecessary operational overhead before scale; a Modular Monolith lets `Cloud` and `Moments` deploy independently when needed while sharing tooling and types.

## Consequences

- `shared` (KMP) owns domain models, business rules, SQLDelight persistence, platform-adapted networking (`CloudEngine`, `HttpMomentsTransport`), `QueuedAsk` queue, and `WordwayCore`'s 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) + `StateFlow` slices behind `SliceInvalidator` (bridged directly to Compose and SwiftUI `@Observable` via SKIE; see `ADR-0008`).
- Native apps (`androidApp`, `iosApp`) own UI, camera, audio, `LocalEngine` runtime adapters, on-device face/plate blurring, App Attestation, push, and widgets; developing Android and iOS in parallel from `M0` prevents JVM-only leaks into `shared`.
- Python GPU workers (`Gemma 4`, `Parakeet`, `PAM`) are never exposed publicly and never persist learner media to disk.
