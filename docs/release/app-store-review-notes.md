# Apple App Store Review Notes — Wordway v1.0

## 1. Privacy Manifest (`PrivacyInfo.xcprivacy`) & Export Compliance
- Bundled at `mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy` (both `WordwayApp` and `WordwayMomentWidgetExtension`).
- `NSPrivacyTracking = false`; zero tracking domains; `ITSAppUsesNonExemptEncryption = false` declared in `Info.plist`; iPhone-only v1.0 (`TARGETED_DEVICE_FAMILY = "1"`).
- Required-reason APIs declared for `UserDefaults` (`CA92.1` + `1C8F.1` for App Group WidgetKit snapshot bridge), `FileTimestamp` (`C617.1`), and `DiskSpace` (`E174.1` for checking free storage before 3-tier model pack downloads).
- Declared `NSPrivacyCollectedDataTypes` (all `Tracking = false`, `AppFunctionality`): `EmailAddress`, `Name` (Moments `displayName`), `UserID`, `PhotosorVideos`, and unlinked `DeviceID`.

## 2. Guideline 5.1.1(v) — No Forced Account Creation, Non-Destructive Sign-Out & In-App Deletion
- Reviewers can exercise the full offline learning loop (`Camera / Point & Speak`, `Collection`, `FSRS-5 Review`, `Progress & 7 Minigames` with starter vocabulary deck, `Settings & OSS Licenses`) **without creating any account**.
- **Conditional Fail-Closed Release Gate (`WORDWAY_ENABLE_MOMENTS=false` default; opt-in `WORDWAY_ENABLE_MOMENTS=true`)**: Release builds default `WORDWAY_ENABLE_MOMENTS=false` (`project.yml` + `IosMomentsReleaseGate.isReleaseMomentsAllowed`), displaying `Cài đặt` directly in slot 5 so no Moments login screen is reachable in Wave 1 v1.0 builds. Wave 2 opt-in builds (`WORDWAY_ENABLE_MOMENTS=true`) enable Moments **only** when both a valid non-local `https://` `WORDWAY_MOMENTS_BASE_URL` and a valid `WORDWAY_GOOGLE_IOS_CLIENT_ID` are provided at build time; any missing or placeholder configuration fails closed to `false` (`ADR-0009`).
- **Non-Destructive Sign-Out (`Đăng xuất Moments`)**: Signed-in learners can sign out at any time via `Moments -> Cài đặt Moments -> Đăng xuất Moments`, invoking best-effort `DELETE /api/moments/v1/sessions/me`, wiping rotating tokens from iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`), and clearing cached Moments state (even while offline) while preserving all device-local offline `Card`s and streaks.
- **Permanent In-App Account Deletion (`Xóa tài khoản Moments`, `F-85`)**: Accessible directly via `Moments -> Cài đặt Moments -> Xóa tài khoản Moments`, calling `DELETE /api/moments/v1/accounts/me` and scheduling 24-hour hard media deletion while keeping local offline `Card`s intact.

## 3. Guideline 4.8 — Native Sign in with Apple Parity, Zero-SPM PKCE Google Sign-In & Secure Storage
- In default **v1.0 Wave 1 release builds (`WORDWAY_ENABLE_MOMENTS=false`)**, zero third-party login screens are presented during review.
- When Moments is enabled (`WORDWAY_ENABLE_MOMENTS=true`), the explicit two-tab onboarding screen (**`Tạo tài khoản Moments (16+)`** and **`Đăng nhập`**) presents all three native providers with equal visual prominence (identical 50pt + 4pt tactile lip geometry, satisfying Apple App Review Guideline 4.8):
  1. **Sign in with Apple (`APPLE`)**: Native `AuthenticationServices` (`ASAuthorizationAppleIDProvider`, `com.apple.developer.applesignin` entitlement) with fresh `SecRandomCopyBytes` `rawNonce` / `CryptoKit` `SHA-256(rawNonce)` anti-replay binding.
  2. **Google Sign-In (`GOOGLE`)**: Built-in `ASWebAuthenticationSession` + `CryptoKit` OAuth 2.0 Authorization Code + S256 PKCE (`WORDWAY_GOOGLE_IOS_CLIENT_ID` reversed client ID redirect URI) with **zero third-party Swift Package Manager (SPM) dependencies** — no `GoogleSignIn-iOS` SDK is linked.
  3. **Two-Step Email OTP (`EMAIL_OTP`)**: Explicit email entry -> 6-digit code bound to `challenge_id` with resend cooldown (`POST /api/moments/v1/auth/email-otp/request`); SMS OTP is intentionally excluded and no manual raw-token text box exists.
- **Hardware-Backed Keychain Storage (`ADR-0009`)**: Rotating `24h` access tokens and `30d` sliding refresh tokens (`POST /api/moments/v1/sessions/refresh`) are persisted exclusively in Apple `Security` Keychain using `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly` (never written to plaintext SQLite or iCloud Backup; legacy SQLite token columns scrubbed by migration `2.sqm`).

## 4. Guideline 1.2 — User-Generated Content (UGC) Safety & Pre-OAuth ICT 16+ Age Gate
- **Pre-OAuth 16+ Age Gate (`F-84`, `AC-07.4`, `ADR-0009`)**: On **`Tạo tài khoản Moments (16+)`**, display name, `date_of_birth`, and 16+ attestation are validated locally (activating under-16 device lockout per `ADR-0004`) **before** launching Apple/Google OAuth sheets or sending an Email OTP request. Server and PostgreSQL checks (`003_moments_sessions_refresh.sql`) evaluate calendar age in Vietnam time (`Asia/Ho_Chi_Minh`, `403 AGE_GATE_UNDER_16`). No child accounts exist.
- **Strict Social Boundaries (`ADR-0004`)**: No comments, no public profiles/follows, no direct messages, no leaderboards. DirectMoments work exclusively between symmetric 2-way friends in a `Circle` (`Vòng bạn bè`, capped at 20). Discover is disabled by default (`F-87`) and exposes only **Save** and **Report** (`F-90`).
- **Pre-Display Moderation (`F-83`, `F-91`, `AC-08.3`)**: Every Moment passes automated text/photo safety checks before display; `ManualCard` cannot be published publicly (`F-86`); mandatory on-device Vision/CoreImage face and license-plate blur is enforced for PublicMoments (`F-91`).
- **Report & Block (`F-83`, `AC-07.5`)**:
  - Reporting creates an `OPEN` case in the internal `MODERATOR` Web Moderation console (`P90 < 24h` SLA).
  - Blocking a sender immediately severs symmetric friendship, removes all Moments from that sender from the app and WidgetKit cache, and anonymizes `source_sender` on previously saved Cards.
- **No Audio Uploads**: Moments accepts square photos (`image/webp`, `image/jpeg`) only; recipients play pronunciation locally via `AVSpeechSynthesizer` (`AC-07.2`).

## 5. Reviewer Walkthrough
1. Open the app -> on **Camera**, tap the Gemma 4 E2B download CTA (or, if Cloud is configured for the review build, tap **"Dùng ngay bằng AI đám mây"** to review and explicitly confirm the Cloud privacy disclosure dialog before switching `ProcessingMode` to Cloud), then point camera / pick a real gallery photo via system `PhotosPicker`, ask a question by voice or keyboard, and save a Card.
2. Open **Thẻ** -> inspect saved Card, create a ManualCard, or switch to **Ôn tập** to complete an FSRS-5 recall & WordCheck session.
3. Open **Chơi** -> play **Phản xạ 60s (Arcade Blitz)** or any of the 6 classic minigames (including interactive **Xếp chữ** letter tiles and honest **Nói đúng từ** speech check) using saved Cards or the built-in starter vocabulary deck.
4. Open **Cài đặt** -> inspect **Mô hình AI ngoại tuyến (Gemma 4 E2B / E4B)**, live on-device Benchmark, explicit Cloud Mode privacy disclosure & withdrawal control, and **Thông tin & Pháp lý** (in-app `THIRD_PARTY_NOTICE.txt` OSS Licenses viewer, Privacy Policy, and Terms of Service links).
5. **Moments Status**:
   - **Default v1.0 Wave 1 build (`WORDWAY_ENABLE_MOMENTS=false`)**: Moments is disabled; no login wall or social UGC feed is exposed in v1.0.
   - **Wave 2 opt-in build (`WORDWAY_ENABLE_MOMENTS=true`)**: Open **Moments** to verify the pre-OAuth 16+ age gate on `Tạo tài khoản Moments (16+)`, equal-prominence **Tiếp tục với Apple** / **Tiếp tục với Google** / **Tiếp tục bằng Email OTP** on both tabs, plus **Đăng xuất Moments** and **Xóa tài khoản Moments** under `Cài đặt Moments`.
