# Google Play Data Safety Declaration — Wordway v1.0

This document maps Wordway v1.0 architecture (`ADR-0001`–`ADR-0004`) directly to Google Play Console's Data Safety questionnaire.

## Core Privacy Posture
- **Offline-first learning core (no account required)**: In default `OFFLINE` `ProcessingMode`, camera photos, microphone recordings, vocabulary `Card`s, FSRS-5 review schedules, streaks, and minigame scores stay 100% on-device inside OS-encrypted SQLite (`SQLDelight`).
- **Wave 1 Launch Scope**: Release Wave 1 ships with `WORDWAY_ENABLE_MOMENTS=false` by default (5-slot navigation shows `Cài đặt` in slot 5). Moments social rows below apply starting Wave 2 when `WORDWAY_ENABLE_MOMENTS=true` is enabled. When `WORDWAY_CLOUD_BASE_URL` is omitted in Release, Cloud Mode is hidden and zero user data leaves the device.
- **Zero third-party ad SDKs and zero cross-app tracking**.
- **Data encrypted in transit**: All Cloud (`/api/cloud/v1`) and Moments (`/api/moments/v1`) traffic uses TLS 1.3; Android Cloud requests are attested via Google Play Integrity SDK (`com.google.android.play:integrity`).

## Data Types Matrix

| Category | Data Type | Collected | Shared with 3rd Parties | Optional / Opt-in | Purpose & Retention |
| :--- | :--- | :---: | :---: | :---: | :--- |
| **Personal info** | Email address / OAuth sub, Display name | Yes (Moments only) | No | Yes (16+ opt-in Moments Account) | Account authentication (`EMAIL_OTP`, Google, Apple; no SMS OTP) and Circle display name. Deleted immediately on `DELETE /api/moments/v1/accounts/me`. |
| **Personal info** | Date of birth (age gate) | Processed server-side | No | Yes (16+ gate) | Server-side verification of 16+ eligibility (`F-84`, Decree 13/2023/ND-CP). Under-16 accounts are never created. |
| **Photos & Videos** | Compressed photos (`<= 1080px`, EXIF/GPS stripped) | Ephemeral (Cloud) / Stored (Moments) | No | Yes | **Cloud**: held strictly in RAM (`ephemeral_media_buffer`), zeroed immediately after SSE/PAM response (`F-41`). **Moments**: square 1:1 photos only; hard-deleted within 24h of TTL expiry, withdrawal, suspension, or account deletion (`F-78`, `F-85`, `F-92`). |
| **Audio** | Voice question / pronunciation clip | Ephemeral (Cloud only) | No | Yes | Processed in RAM during opt-in Cloud Ask or English PAM, then zeroed immediately (`F-41`). **Audio is strictly prohibited on Moments (`422 UNSUPPORTED_MEDIA_TYPE`)**. |
| **Device or other IDs** | Anonymous `X-Device-Id` + Play Integrity token | Yes (Cloud only) | No | Yes | Abuse prevention & daily quota enforcement (`ADR-0003`); never linked to a learner Account. |
| **Device or other IDs** | FCM Push Token | Yes (Moments only) | No | Yes | Refreshing Home-Screen Moment Widget (`moments_cache`, `F-74`) for symmetric Circle friends only. |
| **App activity** | Collection, Topics, Track Level | **Never collected** | No | N/A | Discover fetches 50-item batches using ONLY `targetLanguage` and `cursor`; personalization runs 100% on-device in KMP `DiscoverRanker` (`AC-08.2`). |

## Deletion & User Control
- **Account deletion URL & in-app button**: `DELETE /api/moments/v1/accounts/me` accessible directly in `Moments -> Xóa tài khoản Moments (F-85)`. All sent Moments and media keys are queued for hard deletion within 24 hours; local offline `Card`s remain untouched on the learner's device.
- **Cloud consent withdrawal**: Immediate revocation switches `ProcessingMode` back to `OFFLINE` and cancels any in-flight Cloud asks (`F-34`, `EC-27`).
