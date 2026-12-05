# Apple App Store Review Notes — Wordway v1.0

## 1. Privacy Manifest (`PrivacyInfo.xcprivacy`)
- Bundled at `mobile/iosApp/WordwayApp/PrivacyInfo.xcprivacy`.
- `NSPrivacyTracking = false`; zero tracking domains; required-reason APIs declared for `UserDefaults` (`CA92.1` + `1C8F.1` for App Group WidgetKit snapshot bridge), `FileTimestamp` (`C617.1`), and `DiskSpace` (`E174.1` for checking free storage before 3-tier model pack downloads).

## 2. Guideline 5.1.1(v) — No Forced Account Creation & In-App Account Deletion
- Reviewers can exercise the full offline learning loop (`Ask`, `Collection`, `FSRS-5 Review`, `Progress & Minigames`, `Offline Demo Bundle`) **without creating any account**.
- Optional Moments accounts can be permanently deleted inside the app (`Moments -> Xóa tài khoản Moments (F-85)`), calling `DELETE /api/moments/v1/accounts/me` and scheduling 24-hour hard media deletion.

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

## 5. Reviewer Demo Walkthrough
1. Open the app -> tap any Offline Demo fixture on **Hỏi đáp**, stream bilingual response, and save a Card.
2. Open **Thẻ** -> inspect saved Card & create a ManualCard.
3. Open **Ôn tập** -> complete an FSRS-5 recall & WordCheck check.
4. Open **Chơi** -> view Progress & play a Minigame round.
5. Open **Moments** -> test 16+ age gate (entering a DOB under 16 locks Moments while keeping tabs 1–4 fully usable), or register an eligible 16+ account, test Circle invite, DirectMoment send, and opt-in Discover feed (`"Từ Wordway"` official seeds).
