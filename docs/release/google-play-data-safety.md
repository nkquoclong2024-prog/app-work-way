# Google Play Data Safety Declaration — Wordway v1.0

This document maps Wordway v1.0 architecture (`ADR-0001`–`ADR-0004`) directly to Google Play Console's Data Safety questionnaire.

## Core Privacy Posture
- **Offline-first learning core (no account required)**: In default `OFFLINE` `ProcessingMode`, camera photos, microphone recordings, vocabulary `Card`s, FSRS-5 review schedules, streaks, and minigame scores stay 100% on-device inside OS-encrypted SQLite (`SQLDelight`).
- **v1.0 Release Scope (`WORDWAY_ENABLE_MOMENTS=false` locked)**: Release builds lock `WORDWAY_ENABLE_MOMENTS=false` unconditionally (5-slot navigation shows `Cài đặt` in slot 5) until native Sign in with Apple / Google Sign-In / Email OTP authentication ships in a subsequent release. Moments rows below document the future Wave 2 data posture once Moments is enabled. When `WORDWAY_CLOUD_BASE_URL` is omitted in Release, Cloud Mode is hidden and zero user data leaves the device.
- **Zero third-party ad SDKs, zero Firebase/FCM SDKs in v1.0 APK, and zero cross-app tracking**: The v1.0 Android APK/AAB does not link Firebase Cloud Messaging or collect FCM push tokens.
- **Explicit informed Cloud disclosure**: Switching `ProcessingMode` from `OFFLINE` to `CLOUD` (both from first-run Camera onboarding and from Settings) requires reviewing and confirming the Cloud privacy disclosure dialog before recording `ConsentType.CLOUD_PROCESSING` (`GRANTED`).
- **Data encrypted in transit**: All Cloud (`/api/cloud/v1`) and Moments (`/api/moments/v1`) traffic uses TLS 1.3; Android Cloud requests are attested via Google Play Integrity SDK (`com.google.android.play:integrity`).

## Data Types Matrix

| Category | Data Type | Collected | Shared with 3rd Parties | Optional / Opt-in | Purpose & Retention |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Personal info** | Email address / OAuth sub, Display name | Yes (future Wave 2 Moments only) | No | Yes (16+ opt-in Moments Account; disabled in v1.0) | Account authentication (`EMAIL_OTP`, Google, Apple; no SMS OTP) and `Circle` (`Vòng bạn bè`) display name. Deleted immediately on `DELETE /api/moments/v1/accounts/me`. |
| **Personal info** | Date of birth (age gate) | Processed server-side (future Wave 2 Moments only) | No | Yes (16+ gate; disabled in v1.0) | Server-side verification of 16+ eligibility (`F-84`, Decree 13/2023/ND-CP). Under-16 accounts are never created. |
| **Photos & Videos** | Compressed photos (`<= 1080px`, EXIF/GPS stripped) | Ephemeral (Cloud) / Stored (future Wave 2 Moments) | No | Yes | **Cloud**: held strictly in RAM (`ephemeral_media_buffer`), zeroed immediately after SSE/PAM response (`F-41`). **Moments (Wave 2)**: square 1:1 photos only; hard-deleted within 24h of TTL expiry, withdrawal, suspension, or account deletion (`F-78`, `F-85`, `F-92`). |
| **Audio** | Voice question / pronunciation clip | Ephemeral (Cloud only) | No | Yes | Processed in RAM during opt-in Cloud Ask or English PAM, then zeroed immediately (`F-41`). **Audio is strictly prohibited on Moments (`422 UNSUPPORTED_MEDIA_TYPE`)**. |
| **Device or other IDs** | Anonymous `X-Device-Id` + Play Integrity token | Yes (Cloud only) | No | Yes | Abuse prevention & daily quota enforcement (`ADR-0003`); never linked to a learner Account. |
| **App activity** | Collection, Topics, Track Level | **Never collected** | No | N/A | Discover fetches 50-item batches using ONLY `targetLanguage` and `cursor`; personalization runs 100% on-device in KMP `DiscoverRanker` (`AC-08.2`). |

## Deletion & User Control
- **Account deletion URL & in-app button (Wave 2 Moments)**: `DELETE /api/moments/v1/accounts/me` accessible directly in `Moments -> Xóa tài khoản Moments (F-85)` once Moments is enabled in a future wave (disabled in v1.0 release builds via `WORDWAY_ENABLE_MOMENTS=false`). All sent Moments and media keys are queued for hard deletion within 24 hours; local offline `Card`s remain untouched on the learner's device.
- **Cloud consent withdrawal**: Immediate revocation switches `ProcessingMode` back to `OFFLINE` and cancels any in-flight Cloud asks (`F-34`, `EC-27`).
