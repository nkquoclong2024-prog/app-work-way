# Unified Moments Auth (No 16+ Gate), Learning Hub Navigation, Persisted XP Levels & Gemini-Style Thinking UX

> **Partially superseded by `ADR-0013`**: `Scenario` (`Hội thoại tình huống`) is removed end-to-end, `Chụp` is elevated as a prominent center button on the bottom bar, Card Detail adds in-place photo/sticker editing, and the screen-edge glow thinking overlay is replaced by a 3D Fibonacci dotted-sphere particle orb.

We supersede the `ADR-0004` / `ADR-0009` 16+ age-gate and `date_of_birth` requirement in favor of single-step unified Moments authentication, fix pre-onboarding sign-in back-navigation, merge Cards + Review + Play into a `Học tập` hub so Settings occupies bottom-bar Slot 5, persist real XP levels (`Cấp 1, 2, 3...`) with tiered milestones aligned to `Track.level` (`A1`–`C1`), redesign Card Detail into a compact horizontal hero layout, simplify Ask Results to one clean card + two actions (`"Hỏi ảnh mới"` and `"Lưu vào Bộ thẻ"`), and replace the static Ask thinking card with a full-screen Gemini-style edge glow wave plus real KMP `ThinkingStage` status lines.

## Considered Options

- **Keep 16+ age gate + separate `Đăng ký (16+)` / `Đăng nhập` tabs**: Preserves pre-OAuth DOB verification, but forces new Google/Apple learners through manual DOB entry, burns OAuth nonces on `404` when tapping Google on `Đăng nhập`, and slows onboarding.
- **Keep `Play` in Slot 4 and hide `Settings` behind Home's gear icon**: Splits vocabulary study (`Bộ thẻ` / `Ôn tập`) from `Trò chơi` and duplicates Settings navigation paths across Home, Camera, and modal overlays.
- **Keep ephemeral session XP + `Pre-A1 – A1` CEFR estimate + static 4 milestones**: Contradicts the learner's selected `Track.level` (`A1`–`C1`) on Home, discards earned `+10 XP` / `+60 XP` on restart, and renders overflow counters (`25/10`).
- **Keep stacked Ask Result cards with 12+ competing controls and static bottom thinking card**: Crowds the camera result stage with duplicate `"Quay lại camera"` / `"Cắt lại vật thể"` / follow-up controls and hides on-device Gemma 4 / Cloud inference progress.

## Consequences

- **Pre-Onboarding Auth Overlay (Non-Destructive Back)**: Tapping `"Đã có tài khoản? Đăng nhập"` or `"Tạo tài khoản Moments"` during Onboarding opens Moments Auth as a dedicated full-screen overlay (bottom nav hidden, top-left `← Quay lại` button, Android hardware `BackHandler`) WITHOUT calling `completeOnboarding(...)` until auth succeeds. Returning restores the exact active Onboarding step and draft state.
- **Unified Moments Auth Without 16+ Age Gate (Supersedes `ADR-0004` age-gate clause)**:
  - Drops `date_of_birth`, `age_attested_16_plus`, and `AGE_GATE_UNDER_16` enforcement across `PRD-WordWay.md`, `GLOSSARY.md`, `contracts/openapi/moments-v1.yaml`, forward-only Postgres migration `004`, `server/packages/moments`, KMP `shared`, Android, and iOS.
  - `POST /api/moments/v1/sessions` performs atomic find-or-create (using optional client `display_name` → verified OIDC `name` → email prefix → default fallback) so one unified screen (`Email OTP` at top + `"— hoặc —"` + 1-tap 4-color Google `"G"` button + equal-prominence iOS `apple.logo` SIWA) signs in returning accounts or provisions new accounts in one step.
  - Wave 2 store submissions with `WORDWAY_ENABLE_MOMENTS=true` must declare the corresponding 16+/17+ non-child store age rating while retaining Apple Guideline 1.2 UGC report/block/moderation controls.
- **5-Tab Bottom Bar (`Trang chủ` · `Học tập` · `Chụp` · `Moments` · `Cài đặt`)**:
  - Slot 2 (`Học tập`) merges `Bộ thẻ`, `Ôn tập`, and `Trò chơi` (including `Hội thoại tình huống`) behind a 3-segment switcher; Slot 5 permanently hosts `Cài đặt` (removing Home's duplicate gear icon and separate Settings modal overlay).
  - When `enableMoments == false` (Wave 1 default), the bar renders 4 equal columns (`Trang chủ` · `Học tập` · `Chụp` · `Cài đặt`) without relocating `Trò chơi`.
- **Compact Card Detail Sheet**: Uses a horizontal `96×96 dp/pt` square thumbnail hero (tap to zoom full-screen) paired with Term, IPA, `partOfSpeech`, `difficulty`, Mastery, and inline audio buttons (`Nghe` + `0.75x`), followed by meaning, bilingual example, FSRS recall schedule summary, and unified `"Xóa thẻ"` + `"Gửi bạn"` / `"Đóng"` footer (removing iOS's rigid `420 pt` height cap).
- **Persisted XP Levels & Dynamic Tiered Milestones (`5.sqm`)**: Persists cumulative learner XP in SQLite (`Cấp L` requiring `100 × L` XP per level), replaces the conflicting `Pre-A1 – A1` badge on Home with the live XP Level bar while keeping `Track.level` (`A1`–`C1`) as the Target Proficiency, scales the 4 personal milestones dynamically across tiers aligned to `Track.level`, and derives Home's daily goal target from persisted `dailyGoalMinutes`.
- **Gemini-Style Edge Glow Thinking UX & 2-Action Ask Result**:
  - Adds a lightweight local `ThinkingStage` on `AskPhase.Thinking` (`PREPARING_MEDIA`, `RUNNING_ON_DEVICE`, `CONTACTING_CLOUD`, `OBJECT_DETECTED`, `BUILDING_CARDS`) driving a 60 fps Wordway warm-palette screen-edge glow wave (respecting Reduce Motion) with centered live thinking status lines and a subtle bottom Cancel button.
  - Streamlines non-Scenario Ask Results into a single clean vocabulary card (photo tap-to-crop, optional multi-candidate chip selector, Term + IPA + `🔊`/`0.75x`, Sense, bilingual example) with strictly two bottom actions: **`"Hỏi ảnh mới"`** and **`"Lưu vào Bộ thẻ"`** (switching to `"Đã lưu ✓"` once saved). Multi-turn `Scenario` (`Hội thoại tình huống`) keeps its dedicated reply bar.
