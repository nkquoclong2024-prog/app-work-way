# Wordway

> Offline-first multimodal language learning for Vietnamese learners — point your camera, speak naturally, learn vocabulary with FSRS-5 spaced repetition, practice calibrated English pronunciation, and share cards privately with close friends.

[![Wordway CI](https://github.com/phantatdung233/Wordway/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/phantatdung233/Wordway/actions/workflows/ci.yml)
[![Stack: KMP + TypeScript + Python](https://img.shields.io/badge/stack-KMP%20%7C%20TypeScript%20%7C%20Python-blue)](./docs/adr/0001-kmp-core-modular-monolith-python-gpu.md)
[![Architecture: Offline-First](https://img.shields.io/badge/privacy-offline--first-brightgreen)](./docs/adr/0003-stateless-cloud-with-app-attestation.md)

---

## Table of Contents

- [About](#about)
- [Key Capabilities](#key-capabilities)
- [Monorepo Structure](#monorepo-structure)
- [Packages & Modules](#packages--modules)
- [Prerequisites](#prerequisites)
- [Quick Start](#quick-start)
- [Usage Guide](#usage-guide)
  - [1. Mobile App (Android & iOS)](#1-mobile-app-android--ios)
  - [2. Local Backend Stack (`pnpm dev:stack`)](#2-local-backend-stack-pnpm-devstack)
  - [3. Docker Compose Topology](#3-docker-compose-topology)
- [Testing & Verification](#testing--verification)
- [Architecture & Documentation](#architecture--documentation)
- [Contributing](#contributing)
- [License & Legal Notices](#license--legal-notices)

---

## About

**Wordway** helps Vietnamese (`vi`) learners pick up real-world vocabulary across five target languages — **English (`en`)**, **Japanese (`ja`)**, **Korean (`ko`)**, **Chinese (`zh`)**, and **French (`fr`)** — directly from objects and conversations around them.

Core design principles enforced across the entire codebase:

- **Offline-first & account-optional core (`ADR-0002`)**: Camera asks, vocabulary `Card` collection, FSRS-5 spaced repetition, streaks, and minigames run locally with zero account required.
- **Stateless opt-in Cloud Mode (`ADR-0003`)**: Devices that opt into Cloud inference authenticate anonymously via platform App Attestation (`Play Integrity` / `App Attest`). Photos and audio stay strictly in RAM (`ephemeral_media_buffer`) and are zeroed immediately after each response.
- **Privacy-safe social learning (`ADR-0004`, `ADR-0012`)**: Wordway **Moments** uses unified single-step authentication (Email OTP / Google / Apple; no SMS OTP, no manual Date of Birth form; Wave 2 targets a non-child 16+/17+ store age rating), is limited to a symmetric 20-friend **Circle**, accepts square EXIF-stripped photos only (never sender audio), and has zero comments, follows, DMs, or leaderboards.
- **On-device Discover personalization (`EPIC-08`)**: Opt-in Discover downloads moderated 50-item batches using **only** `targetLanguage` and `cursor`; ranking by Collection Topics and Track Level happens 100% on-device inside KMP `shared`.

---

## Key Capabilities

| Area | Highlights |
| :--- | :--- |
| **Multimodal Ask & On-Device Speech** | Camera + voice bilingual streaming responses, 3 real on-device ONNX speech packs on Android (`Supertonic 3` 4-model flow-matching TTS across 5 supported languages `vi/en/ja/ko/fr` with clean OS TTS routing for `zh`, `Zipformer-vi` 80-mel Kaldi Fbank modified RNN-T Vietnamese ASR, and `Whisper-base` 80-mel Log-Mel KV-cache multilingual ASR with RMS-VAD auto-endpointing, `ADR-0013`), offline demo bundle, and offline Cloud retry queue (`QueuedAsk`). |
| **Collection & FSRS-5 Review** | Deduplicated `Card`s, `ManualCard` & `IncompleteCard` support, multi-photo rotation, Trip/Topic filters, FSRS-5 scheduler, and clock-rollback-safe Streak tracking. |
| **Progress, Minigames & PAM** | Persisted cumulative XP levels (`Cấp 1, 2, 3...`), dynamic tiered milestones aligned to `Track.level` (`A1`–`C1`), `dailyGoalMinutes`-driven daily goal, 7 real-photo minigames, offline `WordCheck`, and calibrated English Pronunciation Assessment (Band feedback without penalizing Mastery). |
| **Direct Moments & Widgets** | Unified single-step auth (Email OTP / Google / Apple, `ADR-0012`), 20-friend symmetric Circle, immutable snapshots (no Mastery/audio), TTL `24h/7d/30d`, 24h hard media purge on withdrawal/deletion, on-device square crop + privacy blur, Android `AppWidgetProvider` & iOS `WidgetKit`. |
| **Discover & Internal Moderation** | 100 curated `"Từ Wordway"` official cold-start seeds (20 per language), `DiscoverRanker` on-device ranking, strict `ADMIN` vs `MODERATOR` internal web consoles. |

---

## Monorepo Structure

Wordway uses a single contract-verified monorepo (`ADR-0005`) coordinated by Gradle Wrapper (KMP/Android), pnpm Workspaces (TypeScript server), and Python (`pyproject.toml`):

```text
.
├── contracts/                  # Canonical JSON Schemas & OpenAPI 3.1 specs (cloud-v1, moments-v1)
├── mobile/
│   ├── shared/                 # KMP core: SQLDelight, FSRS-5, Engines, Moments, DiscoverRanker, WordwayCore (5 scoped modules)
│   ├── androidApp/             # Jetpack Compose UI, photo privacy processor, AppWidgetProvider
│   └── iosApp/                 # SwiftUI UI (iOS 17 @Observable + SKIE), WidgetKit provider, PrivacyInfo.xcprivacy
├── server/
│   └── packages/
│       ├── contracts/          # TypeScript Ajv + Scalar OpenAPI validators
│       ├── server-auth/        # Shared OIDC/JWKS verifier, Google OAuth2 JWT exchange & PRD §5.4 RBAC
│       ├── cloud/              # Stateless /api/cloud/v1 gateway + App Attestation + quotas
│       ├── moments/            # /api/moments/v1 service, unified auth, Circle, seeds, moderation
│       └── admin-web/          # Internal SSR ADMIN Cloud Ops & MODERATOR Web Moderation consoles
├── inference/                  # Stateless Python GPU inference worker (wordway_inference)
├── infra/
│   └── docker/                 # Centralized non-root Dockerfiles (server.Dockerfile, inference.Dockerfile)
├── docs/                       # ADRs, M0 benchmark kit, design kit, release compliance & launch runbooks
├── scripts/                    # check.sh, dev-stack.sh, domain guardrails & release verifier
├── compose.yaml                # Full-stack Docker Compose staging topology
└── PRD-WordWay.md              # Product Requirements Document (v1.0)
```

---

## Packages & Modules

| Module | Runtime | Path | Responsibility |
| :--- | :--- | :--- | :--- |
| **`WordwayShared`** | Kotlin Multiplatform | [`mobile/shared`](./mobile/shared) | Shared domain logic, SQLDelight DB, FSRS-5, `WordwayCore` 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) behind `SliceInvalidator`, `DiscoverRanker`, `HttpMomentsTransport` |
| **`androidApp`** | Android (Compose) | [`mobile/androidApp`](./mobile/androidApp) | Native Android UI, square-photo blur/EXIF strip, `WordwayMomentWidgetProvider` |
| **`WordwayApp`** | iOS (SwiftUI) | [`mobile/iosApp`](./mobile/iosApp) | Native iOS 17+ `@Observable` UI, `WordwayMomentWidget` (`WidgetKit`), `PrivacyInfo.xcprivacy` |
| **`@wordway/contracts`** | TypeScript | [`server/packages/contracts`](./server/packages/contracts) | Shared JSON Schema & OpenAPI 3.1 contract validation |
| **`@wordway/server-auth`** | TypeScript | [`server/packages/server-auth`](./server/packages/server-auth) | Shared OIDC/JWKS verifier, Google service-account OAuth2 token exchange, and strict PRD §5.4 RBAC |
| **`@wordway/cloud`** | Node.js / TS | [`server/packages/cloud`](./server/packages/cloud) | Stateless `/api/cloud/v1` API, App Attestation, daily quotas, SSE ask streaming |
| **`@wordway/moments`** | Node.js / TS | [`server/packages/moments`](./server/packages/moments) | `/api/moments/v1` API, unified find-or-create auth, 20-friend Circle, Discover seeds, moderation queue |
| **`@wordway/admin-web`** | Node.js / TS | [`server/packages/admin-web`](./server/packages/admin-web) | Internal `/admin` (`ADMIN`) & `/moderation` (`MODERATOR`) SSR consoles |
| **`wordway_inference`** | Python 3.11+ | [`inference`](./inference) | Internal stateless GPU/CPU inference worker (`espeak-ng` isolated server-side only) |

---

## Prerequisites

| Tool | Required Version | Used For |
| :--- | :--- | :--- |
| **JDK** | 21 | KMP `shared` & Android Gradle builds |
| **Android SDK** | `compileSdk 36` (`ANDROID_HOME`) | Building/testing `mobile/androidApp` |
| **Node.js & pnpm** | Node `>= 22`, pnpm `12.x` | TypeScript server packages & OpenAPI checks |
| **Python** | `>= 3.11` (CI uses 3.12) | `inference/` worker, contract tests & guardrails |
| **Docker** *(optional)* | Docker Engine + Compose v2 | Full containerized stack (`compose.yaml`) |
| **Xcode** *(optional, macOS)* | Xcode 16+ | Running the SwiftUI iOS app on Simulator/Device |

---

## Quick Start

### 1. Clone and verify the entire monorepo

```bash
git clone https://github.com/phantatdung233/Wordway.git
cd Wordway

# Runs all 4 verification stages: KMP + Android, TypeScript server, Python inference, and guardrails
./scripts/check.sh
# or: pnpm check
```

### 2. Boot the full local backend stack (1 command)

```bash
pnpm dev:stack
# or: ./scripts/dev-stack.sh
```

This launches all 4 local services concurrently with automatic cleanup on `Ctrl+C`:
- **Inference Worker**: `http://127.0.0.1:8090/healthz`
- **Cloud API**: `http://127.0.0.1:8081/api/cloud/v1` (`/healthz`, `/readyz`)
- **Moments API**: `http://127.0.0.1:8082/api/moments/v1` (`/healthz`, `/readyz`)
- **Admin & Moderation Web**: `http://127.0.0.1:8083/admin` & `/moderation` (`/healthz`)

### 3. Build & install the Android Debug APK

```bash
(cd mobile && ./gradlew :androidApp:assembleDebug)
# Output: mobile/androidApp/build/outputs/apk/debug/androidApp-debug.apk

# Install to a connected Android device or running AVD emulator:
adb install -r mobile/androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

---

## Usage Guide

### 1. Mobile App (Android & iOS)

Both Android (`mobile/androidApp`) and iOS (`mobile/iosApp`) share the same **5-tab docked bottom bar** with a prominent elevated `54×54 dp/pt` burnt-orange 3D **`Chụp`** hero button protruding `10 dp/pt` above the bar (`Trang chủ · Học tập · Chụp · Moments · Cài đặt`, or 4 tabs `Trang chủ · Học tập · Chụp · Cài đặt` in Wave 1 default builds where `WORDWAY_ENABLE_MOMENTS=false`), backed directly by KMP `WordwayCore`'s 5 scoped modules (`learner`, `modelPacks`, `ask`, `cards`, `moments`) and `StateFlow` slices (`ADR-0008`, `ADR-0012`, `ADR-0013`):

1. **Trang chủ (`Home`)**: View persisted cumulative XP levels (`Cấp 1, 2, 3...`), learning streaks, daily goals derived from `dailyGoalMinutes`, dynamic tiered milestones aligned to your Track `Level` (`A1`–`C1`), and weakest topic suggestions.
2. **Học tập (`Learn` Hub — 3-segment switcher: `Bộ thẻ` | `Ôn tập` | `Trò chơi`)**:
   - **Bộ thẻ (`Collection`)**: Browse saved cards, filter by `Mastery` / `Trip` / `Incomplete`, create a `ManualCard`, inspect the compact `96×96` horizontal hero Card Detail sheet with tap-to-zoom photo lightbox, in-place **"Đổi ảnh"** photo/gallery/camera replacement + **"Tách nhãn dán vật thể"** (`ObjectSticker`) cutout parity (`ADR-0013`), listen to local TTS, or tap **"Gửi bạn"** (`F-73`) to share directly to friends.
   - **Ôn tập (`Review`)**: Study due cards using the FSRS-5 queue, practice English pronunciation via **WordCheck** or calibrated **PAM** (Band feedback only), and mark recalls to earn XP and advance your Streak.
   - **Trò chơi (`Play`)**: Play 7 real-photo **Minigames** (or demo cards before saving 4 cards) backed by audible gapless background music (`0.45` / soft `0.10` TTS ducking, `ADR-0013`).
3. **Chụp (`Camera / Ask`, default center focal tab)**: 3-style `AskInputStyle` (`Chụp` · `Nói` · `Nhập`), **Offline Demo** prompts (`F-30`), centered 60 fps **3D Fibonacci dotted-sphere thinking orb** (`WordwayThinkingSphereOverlay`) driven by live `ThinkingStage` emissions with Reduce Motion fallback (`ADR-0013`), streamlined 1-card 2-action Ask Results (`"Hỏi ảnh mới"` and `"Lưu vào Bộ thẻ"` / `"Đã lưu ✓"`), and offline Cloud retry queue (`QueuedAsk`).
4. **Moments** *(Wave 2 opt-in, `WORDWAY_ENABLE_MOMENTS=true`)*:
   - Unified single-screen authentication (`EMAIL_OTP`, `GOOGLE`, or `APPLE` on iOS) with atomic find-or-create via `POST /api/moments/v1/sessions` (zero manual DOB/16+ gate; non-destructive pre-onboarding overlay with `← Quay lại`; Wave 2 targets a non-child 16+/17+ store age rating per `ADR-0012`).
   - Manage your 20-friend symmetric **Circle**, send **DirectMoments** (square EXIF-stripped photo, TTL `24h/7d/30d`, optional privacy blur), save received Moments (prompting to create missing language Tracks automatically), Report/Block senders (anonymizing `source_sender` on saved cards), or opt into **Discover** (disabled by default; ranked locally on device).
5. **Cài đặt (`Settings`, permanent Slot 5)**: 5-group settings (`Học tập`, `Âm thanh & Trải nghiệm`, `AI & Gói ngoại tuyến`, `Moments & Quyền riêng tư`, `Thông tin & Pháp lý`), `DeviceTier` assessment, Gemma 4 & the 3 direct-HF ONNX speech packs (`Supertonic 3`, `Zipformer-vi`, `Whisper-base`) with auto-activation and **"Nghe thử"** TTS verification (`ADR-0013`), and explicit opt-in **Cloud Mode** (`F-34`).

### 2. Local Backend Stack (`pnpm dev:stack`)

Once `pnpm dev:stack` is running (using the default local dev tokens printed on startup):

**Check service health:**

```bash
curl -s http://127.0.0.1:8090/healthz
curl -s http://127.0.0.1:8081/healthz
curl -s http://127.0.0.1:8082/healthz
curl -s http://127.0.0.1:8083/healthz
```

**Send a live attested Cloud SSE Ask (Cloud API → Python Inference Worker):**

```bash
DEVICE_ID="11111111-2222-4333-8444-555555555555"
ATTEST="ww-attest.$(node -e "const c=require('crypto');console.log(c.createHmac('sha256','dev-attestation-secret-local').update('${DEVICE_ID}').digest('hex'))")"

curl -N -X POST http://127.0.0.1:8081/api/cloud/v1/asks \
  -H "Content-Type: application/json" \
  -H "X-Device-Id: ${DEVICE_ID}" \
  -H "X-App-Version: 1.0.0" \
  -H "X-App-Attestation: ${ATTEST}" \
  -H "Idempotency-Key: demo-ask-001" \
  -d '{
    "ask_id": "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee",
    "native_language": "vi",
    "target_language": "en",
    "level": "A2",
    "question_text": "Cái cốc này tiếng Anh gọi là gì?"
  }'
```

**Sign in or create a Moments account atomically, opt into Discover, and fetch Japanese `"Từ Wordway"` seeds:**

```bash
ACCESS_TOKEN=$(curl -s -X POST http://127.0.0.1:8082/api/moments/v1/sessions \
  -H "Content-Type: application/json" \
  -d '{
    "auth_provider": "EMAIL_OTP",
    "provider_token": "dev-an@wordway.app",
    "display_name": "An"
  }' | node -e "const d=JSON.parse(require('fs').readFileSync(0,'utf8'));console.log(d.access_token)")

curl -s -X PUT http://127.0.0.1:8082/api/moments/v1/settings/discover \
  -H "Authorization: Bearer ${ACCESS_TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{"discover_enabled": true}'

curl -s "http://127.0.0.1:8082/api/moments/v1/discover?targetLanguage=ja&limit=5" \
  -H "Authorization: Bearer ${ACCESS_TOKEN}"
```

**Inspect internal Web Admin (`ADMIN`) and Web Moderation (`MODERATOR`) consoles:**

```bash
# Cloud Ops console (ADMIN role only; MODERATOR tokens are rejected)
curl -s -H "Authorization: Bearer dev-admin-sso-token-local" http://127.0.0.1:8083/admin

# Safety Moderation queue (MODERATOR role only; ADMIN tokens are rejected)
curl -s -H "Authorization: Bearer dev-mod-sso-token-local" http://127.0.0.1:8083/moderation
```

### 3. Docker Compose Topology

Run the full containerized staging topology built from centralized non-root Dockerfiles in `infra/docker/` (`inference-worker` isolated strictly on the `internal` network per `ADR-0001`):

```bash
docker compose up --build
```

Production deployments **must** override `WORDWAY_ATTESTATION_SECRET`, `WORDWAY_ADMIN_SSO_TOKEN`, and `WORDWAY_MODERATOR_SSO_TOKEN` via secret management (the servers fail fast if required tokens are omitted).

---

## Testing & Verification

Run the complete CI verification suite locally before committing:

```bash
./scripts/check.sh
```

Or target individual layers:

```bash
# 1. KMP shared lint, JVM tests, Android compile & unit tests
(cd mobile && ./gradlew :shared:ktlintCheck :androidApp:ktlintCheck :shared:jvmTest :androidApp:testDebugUnitTest)

# 2. KMP iOS Simulator arm64 compile & Swift syntax check (macOS)
(cd mobile && ./gradlew :shared:compileKotlinIosSimulatorArm64)
swiftc -parse mobile/iosApp/WordwayApp/*.swift

# 3. TypeScript lint, strict typecheck & Vitest suites (all server packages)
pnpm --dir server run check

# 4. Python inference worker format, lint, typecheck & pytest
(cd inference && .venv/bin/ruff format --check . ../scripts && .venv/bin/ruff check . ../scripts && .venv/bin/mypy src tests ../scripts && .venv/bin/pytest -v)

# 5. Cross-stack enum parity, GLOSSARY guardrails & v1.0 release artifact checks
inference/.venv/bin/python scripts/check-domain-guardrails.py
inference/.venv/bin/python scripts/verify-release-readiness.py
```

---

## Architecture & Documentation

- **Product Spec**: [`PRD-WordWay.md`](./PRD-WordWay.md)
- **Domain Ubiquitous Language**: [`GLOSSARY.md`](./GLOSSARY.md)
- **Coding Standards**: [`CODING_STANDARDS.md`](./CODING_STANDARDS.md)
- **Architecture Decision Records**: [`docs/adr/`](./docs/adr/) (`ADR-0001` through `ADR-0013`)
- **Cross-Stack Contracts**: [`contracts/schemas/`](./contracts/schemas/) & [`contracts/openapi/`](./contracts/openapi/)
- **Physical Device Benchmark Kit (M0 HITL)**: [`docs/benchmarks/m0-device-benchmark.md`](./docs/benchmarks/m0-device-benchmark.md)
- **Store Compliance & Launch Runbooks (M6)**:
  - [`docs/release/google-play-data-safety.md`](./docs/release/google-play-data-safety.md)
  - [`docs/release/app-store-review-notes.md`](./docs/release/app-store-review-notes.md)
  - [`docs/release/third-party-licenses.md`](./docs/release/third-party-licenses.md)
  - [`docs/release/v1.0-launch-runbook.md`](./docs/release/v1.0-launch-runbook.md)

---

## Contributing

1. Review [`CODING_STANDARDS.md`](./CODING_STANDARDS.md) and [`GLOSSARY.md`](./GLOSSARY.md) (mechanical CI guardrails enforce canonical enum alignment across all 5 stacks and Seam 1 encapsulation on `WordwayCore`).
2. Create a feature branch from `main`.
3. Ensure `./scripts/check.sh` passes completely with zero warnings or guardrail errors.
4. Open a Pull Request linking the originating GitHub issue.

---

## License & Legal Notices

This repository is currently private/proprietary to Wordway (`v1.0`). Open-source third-party attributions (including Apache 2.0 reference architecture notes from Google AI Edge Gallery, open-weight ML model review requirements, and strict server-side GPLv3 isolation of `espeak-ng`) are documented in [`docs/release/third-party-licenses.md`](./docs/release/third-party-licenses.md).
