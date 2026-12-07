# Apple App Store Review Notes — Wordway v1.0

## 1. Privacy Manifest (`PrivacyInfo.xcprivacy`) & Export Compliance
- Bundled at `mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy` (both `WordwayApp` and `WordwayMomentWidgetExtension`).
- `NSPrivacyTracking = false`; zero tracking domains; `ITSAppUsesNonExemptEncryption = false` declared in `Info.plist`; iPhone-only v1.0 (`TARGETED_DEVICE_FAMILY = "1"`).
- Required-reason APIs declared for `UserDefaults` (`CA92.1` + `1C8F.1` for App Group WidgetKit snapshot bridge), `FileTimestamp` (`C617.1`), and `DiskSpace` (`E174.1` for checking free storage before 3-tier model pack downloads).
- Declared `NSPrivacyCollectedDataTypes` (all `Tracking = false`, `AppFunctionality`): `EmailAddress`, `Name` (Moments `displayName`), `UserID`, `PhotosorVideos`, and unlinked `DeviceID`.

## 2. Guideline 5.1.1(v) — No Forced Account Creation & In-App Account Deletion
- Reviewers can exercise the full offline learning loop (`Camera / Point & Speak`, `Collection`, `FSRS-5 Review`, `Progress & 7 Minigames` with starter vocabulary deck, `Settings & OSS Licenses`) **without creating any account**.
- **v1.0 Release Gate (`WORDWAY_ENABLE_MOMENTS=false`)**: Release builds unconditionally lock `WORDWAY_ENABLE_MOMENTS=false` until native Sign in with Apple (`AuthenticationServices`), Google Sign-In, and Email OTP client flows ship in a dedicated follow-up release. In v1.0, slot 5 displays `Cài đặt` directly and no Moments account creation or sign-in screen is reachable.
- When Moments launches in Wave 2, accounts can be permanently deleted inside the app (`Moments -> Cài đặt Moments -> Xóa tài khoản Moments (F-85)`), calling `DELETE /api/moments/v1/accounts/me` and scheduling 24-hour hard media deletion while keeping local offline `Card`s intact.

## 3. Guideline 4.8 — Sign in with Apple Parity (Wave 2 Gate)
- In **v1.0 release builds (`WORDWAY_ENABLE_MOMENTS=false`)**, zero third-party login screens are presented during review.
- Before enabling Moments in a future Wave 2 release (`F-71`), native `AuthenticationServices` **Sign in with Apple (`APPLE`)** with equal visual prominence alongside **Google Sign-In (`GOOGLE`)** and **Email OTP (`EMAIL_OTP`; SMS OTP intentionally excluded)** is a mandatory pre-release gate.

## 4. Guideline 1.2 — User-Generated Content (UGC) Safety & 16+ Age Gate (Wave 2 Architecture)
- **16+ Age Gate (`F-84`, `AC-07.4`)**: Enforced both on-device (with local retry lockout) and server-side (`403 AGE_GATE_UNDER_16`). No child accounts exist.
- **Strict Social Boundaries (`ADR-0004`)**: No comments, no public profiles/follows, no direct messages, no leaderboards. DirectMoments work exclusively between symmetric 2-way friends in a `Circle` (`Vòng bạn bè`, capped at 20). Discover is disabled by default (`F-87`) and exposes only **Save** and **Report** (`F-90`).
- **Pre-Display Moderation (`F-83`, `F-91`, `AC-08.3`)**: Every Moment passes automated text/photo safety checks before display; `ManualCard` cannot be published publicly (`F-86`); mandatory on-device face/license-plate blur is enforced for PublicMoments (`F-91`).
- **Report & Block (`F-83`, `AC-07.5`)**:
  - Reporting creates an `OPEN` case in the internal `MODERATOR` Web Moderation console (`P90 < 24h` SLA).
  - Blocking a sender immediately severs symmetric friendship, removes all Moments from that sender from the app and WidgetKit cache, and anonymizes `source_sender` on previously saved Cards.
- **No Audio Uploads**: Moments accepts square photos (`image/webp`, `image/jpeg`) only; recipients play pronunciation locally via `AVSpeechSynthesizer` (`AC-07.2`).

## 5. Reviewer Walkthrough (v1.0 Offline-First + Optional Cloud, `WORDWAY_ENABLE_MOMENTS=false`)
1. Open the app -> on **Camera**, tap the Gemma 4 E2B download CTA (or, if Cloud is configured for the review build, tap **"Dùng ngay bằng AI đám mây"** to review and explicitly confirm the Cloud privacy disclosure dialog before switching `ProcessingMode` to Cloud), then point camera / pick a real gallery photo via system `PhotosPicker`, ask a question by voice or keyboard, and save a Card.
2. Open **Thẻ** -> inspect saved Card, create a ManualCard, or switch to **Ôn tập** to complete an FSRS-5 recall & WordCheck session.
3. Open **Chơi** -> play **Phản xạ 60s (Arcade Blitz)** or any of the 6 classic minigames (including interactive **Xếp chữ** letter tiles and honest **Nói đúng từ** speech check) using saved Cards or the built-in starter vocabulary deck.
4. Open **Cài đặt** -> inspect **Mô hình AI ngoại tuyến (Gemma 4 E2B / E4B)**, live on-device Benchmark, explicit Cloud Mode privacy disclosure & withdrawal control, and **Thông tin & Pháp lý** (in-app `THIRD_PARTY_NOTICE.txt` OSS Licenses viewer, Privacy Policy, and Terms of Service links).
5. **Moments Status**: Moments is intentionally disabled in v1.0 release builds (`WORDWAY_ENABLE_MOMENTS=false`); no login wall or social UGC feed is exposed in v1.0.
