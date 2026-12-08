# Third-Party Licenses & Model Weights Compliance Audit (PRD Appendix C)

Before signing production Google Play / App Store builds for **Wordway v1.0**, Legal and Release Engineering must confirm every item below.

## 1. Open-Source Code & Reference Implementations

| Component | Upstream / Scope | License | Status / Obligations |
| :--- | :--- | :--- | :--- |
| **Google AI Edge Gallery (XR Language Teacher reference)** | Architecture reference for dual-pass camera+audio learning loop | Apache 2.0 | Preserve copyright/Apache 2.0 notice in `NOTICE` / About screen; do NOT imply Google endorsement or use Google branding/logos. |
| **Google AI Edge LiteRT-LM (`litertlm-android` 0.20.1 / iOS runtime)** | `mobile/androidApp`, `mobile/iosApp` primary offline VLM runtime (`ADR-0002`) | Apache 2.0 | Standard Apache 2.0 attribution included in OSS notices bundle (`THIRD_PARTY_NOTICE.txt`). |
| **Google MediaPipe Tasks Vision (`com.google.mediapipe:tasks-vision` 1.3.0)** | `mobile/androidApp` on-device interactive `ObjectSticker` segmentation | Apache 2.0 | Standard Apache 2.0 attribution included in root and Android `mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt` (not shipped in iOS IPA). |
| **AndroidX Credentials (`androidx.credentials:credentials` 1.5.0, `androidx.credentials:credentials-play-services-auth` 1.5.0)** | `mobile/androidApp` native Credential Manager Google Sign-In (`ADR-0009`) | Apache 2.0 | Android-only; standard Apache 2.0 attribution included in root and Android `mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt` (never bundled or listed in iOS `THIRD_PARTY_NOTICE.txt`). |
| **Google Identity Services (`com.google.android.libraries.identity.googleid:googleid` 1.1.1)** | `mobile/androidApp` native Google ID token credential option (`ADR-0009`) | Apache 2.0 | Android-only; standard Apache 2.0 attribution included in root and Android `mobile/androidApp/src/main/assets/THIRD_PARTY_NOTICE.txt` (never bundled or listed in iOS `THIRD_PARTY_NOTICE.txt`). |
| **Kotlin Multiplatform, SQLDelight, Jetpack Compose & AndroidX** | `mobile/shared`, `mobile/androidApp` (AndroidX/Compose omitted from iOS notice; deprecated `androidx.security:security-crypto` explicitly excluded) | Apache 2.0 | Standard Apache 2.0 attribution included in per-platform `THIRD_PARTY_NOTICE.txt`. Token encryption on Android uses platform `AndroidKeyStore` AES-256-GCM directly. |
| **SKIE (Touchlab)** | `mobile/iosApp` Swift/Kotlin coroutine & sealed-class interop | Apache 2.0 | Standard Apache 2.0 notice included in root and iOS `mobile/iosApp/WordwayApp/THIRD_PARTY_NOTICE.txt`. |
| **Apple First-Party iOS Frameworks (`AuthenticationServices`, `CryptoKit`, `Security`)** | `mobile/iosApp` Sign in with Apple, `ASWebAuthenticationSession` OAuth 2.0 S256 PKCE Google Sign-In, nonces, and Keychain `ThisDeviceOnly` storage (`ADR-0009`) | Apple SDK Terms | Built-in OS frameworks only — **zero third-party Swift Package Manager (SPM) dependencies** (no `GoogleSignIn-iOS` SPM package) are linked into the iOS IPA. |
| **Node.js, Ajv, Scalar OpenAPI Parser, Vitest** | `server/` | MIT | Standard MIT notices (runtime dependencies only in production container). |
| **Pydantic, jsonschema** | `inference/` | MIT | Standard MIT notices. |
| **OpenPronounce (PAM reference)** | `inference/` Cloud PAM baseline | MIT | Retain MIT license text. |
| **Nunito & Be Vietnam Pro typefaces** | `mobile/androidApp/src/main/res/font/`, `mobile/iosApp/WordwayApp/Fonts/` | SIL OFL 1.1 | Bundled static TTFs with full Vietnamese diacritics; retain SIL Open Font License 1.1 notice in app credits. |
| **`espeak-ng` (phonemizer for Cloud PAM)** | `inference/` GPU worker **ONLY** | **GPLv3** | **HARD ARCHITECTURAL RULE**: NEVER link or bundle `espeak-ng` inside Android APK or iOS IPA! Keep strictly isolated inside server-side `inference/` container (no client distribution; communicate only over internal HTTP). |

## 2. Open-Weight ML Models & Datasets (Legal Sign-Off Required Before Packaging)

| Asset | Tier / Target | Upstream License | Pre-GA Verification Required |
| :--- | :--- | :--- | :--- |
| **Gemma 4 E2B IT (`gemma-4-E2B-it.litertlm`) & Gemma 4 E4B IT (`gemma-4-E4B-it.litertlm`)** | Offline Core (`CORE_OFFLINE`) & Cloud GPU | Apache 2.0 | Bundled Apache 2.0 attribution & acceptable-use notice in `THIRD_PARTY_NOTICE.txt` (root, Android `assets/`, iOS bundle) and in-app `Cài đặt -> Thông tin & Pháp lý -> Giấy phép mã nguồn mở`; SHA-256 checksums pinned in `ModelPackCatalog` and `server/packages/cloud/src/service.ts`. |
| **MediaPipe MagicTouch (`magic_touch.tflite`)** | Android on-device `ObjectSticker` interactive subject segmentation (`mobile/androidApp/src/main/assets/magic_touch.tflite`) | Apache 2.0 | Bundled in Android APK/AAB only; Apache 2.0 attribution included in root and Android `THIRD_PARTY_NOTICE.txt` (iOS uses Apple Vision `VNGenerateForegroundInstanceMaskRequest`). |
| **Parakeet-TDT 0.6B (ASR)** | Offline Core / Target Language packs | CC-BY-4.0 / NVIDIA Open Model License (verify exact checkpoint) | Confirm exact Hugging Face checkpoint license before uploading signed model pack manifest. |
| **Kokoro-82M (`kokoro_int8_fp16.litertlm`)** | Offline Target Language speech packs (`JA`, `KO`, `ZH`) | Apache 2.0 | Retain Apache 2.0 notice; checksum pinned in `ModelPackCatalog`. |
| **Pocket-TTS (`pocket_tts_en_int8.litertlm` / `pocket_tts_fr_int8.litertlm`)** | Offline Target Language speech packs (`EN`, `FR`) | CC-BY-4.0 | Retain CC-BY-4.0 attribution notice in app About screen / `NOTICE`; checksum pinned in `ModelPackCatalog`. |
| **`facebook/wav2vec2-lv-60-espeak-cv-ft`** | Cloud PAM (`inference/`) | Apache 2.0 | Permitted for commercial server inference; keep Apache 2.0 notice. |
| **`speechocean762`** | Internal PAM calibration benchmark | Apache 2.0 | Benchmark/training reference only; supplement with consented Vietnamese learner dataset (30–50 speakers) per Appendix B. |

## 3. Trademark & AI Disclaimers
- Verify trademark availability for **"Wordway"** on Google Play, Apple App Store, and target regional registries (Vietnam + international).
- Keep in-app AI disclaimer visible in `Cài đặt -> Thông tin & Pháp lý` alongside platform-tailored `THIRD_PARTY_NOTICE.txt`, Privacy Policy (`WORDWAY_PRIVACY_POLICY_URL`), and Terms of Service (`WORDWAY_TERMS_URL`): AI-generated explanations and pronunciation Band feedback are learning aids, not official language certifications (`F-11`, `F-50`, `F-63`).
- Keep Vietnam Decree 13/2023/ND-CP legal sign-off on 16+ Moments age verification (`F-84`) and data residency/DPA for Object Storage & automated moderation providers.
