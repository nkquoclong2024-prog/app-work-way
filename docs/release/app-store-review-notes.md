# Apple App Store Review Notes — Wordway v1.0

## 1. Privacy Manifest (`PrivacyInfo.xcprivacy`)
- Bundled at `mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy`.
- `NSPrivacyTracking = false`; zero tracking domains; required-reason APIs declared for `UserDefaults` (`CA92.1` + `1C8F.1` for App Group WidgetKit snapshot bridge), `FileTimestamp` (`C617.1`), and `DiskSpace` (`E174.1` for checking free storage before 3-tier model pack downloads).

## 2. Guideline 5.1.1(v) — No Forced Account Creation & In-App Account Deletion
- Reviewers can exercise the full offline learning loop (`Camera / Point & Speak`, `Collection`, `FSRS-5 Review`, `Progress & 7 Minigames` with starter vocabulary deck, `Settings & OSS Licenses`) **without creating any account**.
- Wave 1 Release builds default to `WORDWAY_ENABLE_MOMENTS=false`; optional Wave 2 Moments accounts can be permanently deleted inside the app (`Moments -> Cài đặt Moments -> Xóa tài khoản Moments (F-85)`), calling `DELETE /api/moments/v1/accounts/me` and scheduling 24-hour hard media deletion.

## 3. Guideline 4.8 — Sign in with Apple Parity
- Whenever Moments sign-in is presented (`F-71`), **Sign in with Apple (`APPLE`)** is offered with equal visual prominence alongside **Google (`GOOGLE`)** and **Email OTP (`EMAIL_OTP`)**. SMS OTP is intentionally excluded.

## 4. Guideline 1.2 — User-Generated Content (UGC) Safety & 16+ Age Gate
- **16+ Age Gate (`F-84`, `AC-07.4`)**: Enforced both on-device (with local retry lockout) and server-side (`403 AGE_GATE_UNDER_16`). No child accounts exist.
- **Strict Social Boundaries (`ADR-0004`)**: No comments, no public profiles/follows, no direct messages, no leaderboards. DirectMoments work exclusively between symmetric 2-way friends (capped at 20). Discover is disabled by default (`F-87`) and exposes only **Save** and **Report** (`F-90`).
- **Pre-Display Moderation (`F-83`, `F-91`, `AC-08.3`)**: Every Moment passes automated text/photo safety checks before display; `ManualCard` cannot be published publicly (`F-86`); mandatory on-device face/license-plate blur is enforced for PublicMoments (`F-91`).
- **Report & Block (`F-83`, `AC-07.5`)**:
  - Reporting creates an `OPEN` case in the internal `MODERATOR` Web Moderation console (`P90 < 24h` SLA).
  - Blocking a sender immediately severs symmetric friendship, removes all Moments from that sender from the app and WidgetKit cache, and anonymizes `source_sender` on previously saved Cards.
- **No Audio Uploads**: Moments accepts square photos (`image/webp`, `image/jpeg`) only; recipients play pronunciation locally via `AVSpeechSynthesizer` (`AC-07.2`).

## 5. Reviewer Walkthrough (Wave 1 Offline-First + Optional Cloud)
1. Open the app -> on **Camera**, tap the Gemma 4 E2B download CTA (or switch to optional Cloud Mode if enabled for the review build), then point camera / pick a real gallery photo via system `PhotosPicker`, ask a question by voice or keyboard, and save a Card.
2. Open **Thẻ** -> inspect saved Card, create a ManualCard, or switch to **Ôn tập** to complete an FSRS-5 recall & WordCheck session.
3. Open **Chơi** -> play **Phản xạ 60s (Arcade Blitz)** or any of the 6 classic minigames (including interactive **Xếp chữ** letter tiles and honest **Nói đúng từ** speech check) using saved Cards or the built-in starter vocabulary deck.
4. Open **Cài đặt** -> inspect **Mô hình AI ngoại tuyến (Gemma 4 E2B / E4B)**, live on-device Benchmark, and **Thông tin & Pháp lý** (in-app `THIRD_PARTY_NOTICE.txt` OSS Licenses viewer, Privacy Policy, and Terms of Service links).
5. *(Wave 2 builds with `WORDWAY_ENABLE_MOMENTS=true`)* Open **Moments** -> test 16+ age gate (entering a DOB under 16 locks Moments while keeping tabs 1–4 fully usable), or register an eligible 16+ account, test Circle invite, DirectMoment send with on-device face/plate blur, and opt-in Discover feed.
