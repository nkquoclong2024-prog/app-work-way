# Third-Party Licenses & Model Weights Compliance Audit (PRD Appendix C)

Before signing production Google Play / App Store builds for **Wordway v1.0**, Legal and Release Engineering must confirm every item below.

## 1. Open-Source Code & Reference Implementations

| Component | Upstream / Scope | License | Status / Obligations |
| :--- | :--- | :--- | :--- |
| **Google AI Edge Gallery (XR Language Teacher reference)** | Architecture reference for dual-pass camera+audio learning loop | Apache 2.0 | Preserve copyright/Apache 2.0 notice in `NOTICE` / About screen; do NOT imply Google endorsement or use Google branding/logos. |
| **Kotlin Multiplatform, SQLDelight, Jetpack Compose, Ktor** | `mobile/shared`, `mobile/androidApp` | Apache 2.0 | Standard Apache 2.0 attribution included in OSS notices bundle. |
| **SKIE (Touchlab)** | Swift/Kotlin coroutine & sealed-class interop | Apache 2.0 | Standard Apache 2.0 notice. |
| **Node.js, Ajv, Scalar OpenAPI Parser, Vitest** | `server/` | MIT | Standard MIT notices (runtime dependencies only in production container). |
| **Pydantic, jsonschema** | `inference/` | MIT | Standard MIT notices. |
| **OpenPronounce (PAM reference)** | `inference/` Cloud PAM baseline | MIT | Retain MIT license text. |
| **Nunito & Be Vietnam Pro typefaces** | `mobile/androidApp/src/main/res/font/`, `mobile/iosApp/WordwayApp/Fonts/` | SIL OFL 1.1 | Bundled static TTFs with full Vietnamese diacritics; retain SIL Open Font License 1.1 notice in app credits. |
| **`espeak-ng` (phonemizer for Cloud PAM)** | `inference/` GPU worker **ONLY** | **GPLv3** | **HARD ARCHITECTURAL RULE**: NEVER link or bundle `espeak-ng` inside Android APK or iOS IPA! Keep strictly isolated inside server-side `inference/` container (no client distribution; communicate only over internal HTTP). |

## 2. Open-Weight ML Models & Datasets (Legal Sign-Off Required Before Packaging)

| Asset | Tier / Target | Upstream License | Pre-GA Verification Required |
| :--- | :--- | :--- | :--- |
| **Gemma 4 (multimodal VLM)** | Offline Core (`CORE_OFFLINE`) & Cloud GPU | Gemma Terms of Use | Confirm commercial mobile redistribution & acceptable-use disclosures in Terms of Service + model notice screen. |
| **Parakeet-TDT 0.6B (ASR)** | Offline Core / Target Language packs | CC-BY-4.0 / NVIDIA Open Model License (verify exact checkpoint) | Confirm exact Hugging Face checkpoint license before uploading signed model pack manifest. |
| **Kokoro-82M / PocketTTS / Phonon (TTS)** | Offline Core / Target Language packs | Apache 2.0 / MIT (verify exact checkpoint) | Verify exact checkpoint weights license & checksum pinned in `ModelPackManifest`. |
| **`facebook/wav2vec2-lv-60-espeak-cv-ft`** | Cloud PAM (`inference/`) | Apache 2.0 | Permitted for commercial server inference; keep Apache 2.0 notice. |
| **`speechocean762`** | Internal PAM calibration benchmark | Apache 2.0 | Benchmark/training reference only; supplement with consented Vietnamese learner dataset (30–50 speakers) per Appendix B. |

## 3. Trademark & AI Disclaimers
- Verify trademark availability for **"Wordway"** on Google Play, Apple App Store, and target regional registries (Vietnam + international).
- Keep in-app AI disclaimer visible: AI-generated explanations and pronunciation Band feedback are learning aids, not official language certifications (`F-11`, `F-50`, `F-63`).
- Keep Vietnam Decree 13/2023/ND-CP legal sign-off on 16+ Moments age verification (`F-84`) and data residency/DPA for Object Storage & automated moderation providers.
