# Wordway AI Slop Research & Codebase Audit

**Date:** 2026-12-06  
**Scope:** Full mobile stack (`mobile/shared`, `mobile/androidApp`, `mobile/iosApp`) plus live device pixel audit on MuMuPlayer (`1440x2560`).

---

## 1. Taxonomy of "AI Slop" in Mobile Apps (Primary Sources)

"AI slop" refers to superficially polished, high-probability machine defaults produced without real user context, edge-case engineering, or human editorial restraint. Across design, writing, and software engineering, primary industry taxonomies converge on five concrete telltale categories:

| Category | Concrete Telltale Signs | Primary Reference |
| :--- | :--- | :--- |
| **1. Visual & Surface Clichés** | Cookie-cutter card grids; **boxes inside boxes** (redundant nested borders); decorative floating blobs/sparkles on utility screens; slapping Sparkle (`✨`) icons onto non-AI actions; stamping the brand logo onto every tab; sub-44pt/48dp touch targets; low contrast. | Anthropic `frontend-design` anti-slop guidance; Apple HIG (44pt hit target) & Material/WCAG AA; Paralect / SmoothUI / Muzli UI audits |
| **2. UX Writing & Copywriting Slop** | Overuse of em-dashes (`—`), middle-dot (`·`) brochure chains, parenthetical English qualifiers (`(Persona)`, `(Discover)`), robotic developer/spec jargon exposed to end users (`SHA-256`, `TTFT`, `RAM ≥ 8 GB`, `MODERATOR`, `v1.0`, `FSRS-5`, `mirror`), raw enums/ISO codes (`noun · A2`, `tiếng EN`), hollow cheerleading (`Xuất sắc!`, `Play • Learn • Grow`), and literal translations (`Học từ từ...` = "learn slowly"). | Wikipedia `WP:AISIGNS` (*Signs of AI writing*); NNG plain-language UX writing guidelines |
| **3. Interaction & "Happy Path" Slop** | **Artificial splash & fake loading delays** (`900ms` cold splash, `860ms` fake loader before instant synchronous SQLite games); placebo controls (`0.75x` slow button doing identical playback as normal button); hardcoded/fake charts (`T2..CN` stamped onto rolling 7 days, hardcoded `0.25` progress bars, `100%` full bar on 0 due cards); timer formatting bugs (`0:60`); silent `try?` catches displaying false-success banners even when operations fail. | NIX / software engineering anti-slop checklists; live interactive inspection |
| **4. Cross-Platform & Glossary Drift** | Divergent naming/interactions across Android vs iOS (English `"Coach"` vs Vietnamese `"Giáo viên"` vs KMP `"Gia sư bài bản"`); banned domain terminology (`Combo` violating `GLOSSARY.md`); platform-specific error text (`Google Play Services`) shown on iOS. | Project `GLOSSARY.md` & `CODING_STANDARDS.md` |
| **5. Code & Comment Clop** | Unreachable dead UI left behind after feature cuts (`ObjectHunt` ~200 LOC, self-report `"Trả lời đúng"` fallback); undeclared symbols left by partial refactors (`matchedDemoFixture`); copy-pasted platform helpers bypassing shared KMP (`transcriptMatchesTargetTerm` duplicating `WordCheckEvaluator`); ephemeral AI narration comments (`exact Shot 2 feel!`, `Figma 346:561`, `M9-T4`, `Ticket #65`) and `*FigmaArena` function names. | Repo `CODING_STANDARDS.md` & `ADR-0001` |

---

## 2. Concrete AI Slop Findings in Wordway

### High Severity
1. **Artificial Splash & Pre-Minigame Fake Loaders + Broken Tagline + English Leak**
   - `WordwayAppShell.kt:90,135` & `WordwayTabsView.swift:32,53`: 900ms fake splash delaying instant Camera launch.
   - `ProgressAndPlayScreen.kt:134` & `WordwayTabsView.swift:1268`: 860ms fake progress bar flashing hardcoded English `"Play • Learn • Grow"` before instant synchronous minigames.
   - `HomeScreen.kt:130`, `WordwayAppShell.kt:137`, `WordwayTabsView.swift:55,242`: `"Học từ từ thế giới quanh bạn"` accidentally reads as *"learn slowly"* (`từ từ`).
2. **Placebo `0.75x` Slow-Playback Turtle Button & Choppy Normal TTS**
   - `TtsOrchestrator.kt:164`: `speakWordByWord` forces `0.75f` slow rate & word splitting; Android `ReviewScreen.kt:419,432`, `ProgressAndPlayScreen.kt:279`, `AskScreen.kt:764` use it for BOTH normal and `0.75x` slow buttons! Meanwhile iOS `ProgressPlayTabView` calls normal `1.0x` `speakTerm` on the `0.75x` Turtle button (`WordwayTabsView.swift:1401,1457`).
3. **Developer / ML / PRD Jargon & Technical Telemetry Wall in Settings + Core Copy**
   - `PacksAndSettingsScreen.kt:167-282` & `WordwayTabsView.swift:1884-1960`: Settings opens with raw ML diagnostics (`Thiết bị nhóm C`, `RAM 5959 MB`, `NPU`, `TTFT`, `Decode tok/s`, `Prefill tok/s`, `LiteRT-LM`, `SHA-256`, duplicate `Benchmark` buttons).
   - `PronunciationCoordinator.kt:119,124`, `ModelPackManager.kt:126,143,159`, `CoreErrorFormatter.kt:32,103,119`, `WordwayStore.swift:373-550`, `WordwayMomentWidget.swift:95,113`, `AskScreen.kt:1592`: Leaks `v1.0`, `PAM`, `WordCheck`, `Offline giữ thuần khiết`, `Gemma 4 E2B/E4B`, `SHA-256`, `Google Play Services` (on iOS!), `hàng đợi MODERATOR`, `xóa cứng`, `đối xứng`, `xếp hạng cục bộ`, `lô Discover (50 thẻ)`, and raw English `error.reason` strings.
4. **Undeclared Swift Identifier & Raw Errors / Enums / ISO Codes in UI**
   - `WordwayAskTabView.swift:530`: References removed `matchedDemoFixture` (compile error!).
   - `ReviewScreen.kt:519`, `AskScreen.kt:553,1031`, `MomentsScreen.kt:405,506`: Print raw Kotlin `${error}` instead of `CoreErrorFormatter.formatVi(...)`.
   - `WordwayAskTabView.swift:891`: Renders raw English `noun · A2` enum; `AskScreen.kt:258` & `WordwayAskTabView.swift:72`: Renders `"tiếng EN"` / `"tiếng JA"`; `MomentsScreen.kt:1402` & `WordwayMomentsTabView.swift:521`: Renders raw `"24h"/"7d"/"30d"`.
5. **Silent Failures & False-Success Notices**
   - `WordwayStore.swift`: 10+ methods use `_ = try? await` and unconditionally announce success even when `CoreResult.Failure` occurred, ignore `SaveCardOutcome.DuplicateMatch`, or fabricate incorrect error causes (`16+` / `Thẻ tự tạo`).
   - `PacksAndSettingsScreen.kt:93-100`: `openExternalUrl` silently swallows errors.
6. **Broken Charts, Timers, & Gameplay Polish**
   - `HomeScreen.kt:590` & `WordwayTabsView.swift:536`: Hardcode `T2..CN` onto rolling 7 days so today is always labeled `"CN"` (Sunday) and highlight Sunday instead of today.
   - `ReviewScreen.kt:231` (0 due cards shows 100%-full green bar); `WordwayTabsView.swift:868` (iOS hardcodes fake `0.25` progress bar).
   - `CollectionScreen.kt:130`: Shows 5 filter chips (`Thiếu dữ liệu`) and `"Chưa có thẻ phù hợp"` even when the learner has 0 total cards.
   - `ArcadeBlitzPlayStage.kt:159,254,320` & `WordwayArcadeBlitzView.swift:184,231`: Show `"0:60"` timer, mislabel `"Từ mới"`, and restart Android's timer loop on batch refresh.
   - `ProgressAndPlayScreen.kt:756` & `WordwayTabsView.swift:1532`: `MATCH_PHOTO_TERM` prints both `term` and `sense` with zero photos!
   - `MinigameEngine.kt:497` & keyboard suggestions hardcode English for non-English tracks.
   - `ProgressAndPlayScreen.kt:1723` & `WordwayTabsView.swift:1548`: `"Combo xN!"` violates `GLOSSARY.md` (`_Avoid_: Combo`).

### Medium & Low Severity
7. **Visual Slop**: Sparkle (`SPARKLE`) icons slapped onto Trips, Moments, Downloads, Send, Letter Scramble, and every dialog; `Wordway` logo stamped on all 4 tabs + Quit overlay; redundant top-right Settings gear on Home when Settings is in slot 5; floating blobs/sparkles on utility screens (Settings, Collection, Review, Moments); nested bordered boxes on Home; sub-44dp hit targets (`28dp` crop pencil, `32-36dp` close/speaker/flag buttons).
8. **UX Writing Slop**: Excessive em-dashes (`—`, e.g., `"Quên — Ôn lại"`), middle-dot brochure chains, parenthetical English (`(Persona)`, `(Discover)`, `(16+)`), robotic phrasing (`"Hệ thống nghe được"`), Persona label mismatch (`Coach` vs `Giáo viên` vs `Gia sư bài bản`).
9. **Dead Code & Noisy AI Comments**: ~200 LOC unreachable `ObjectHunt` UI, dead self-report fallback in `StandardQuestionArena`, unused `WordwayTileMascot`/`WordwayMascotBadge`/`WordwayMascotThinkingBanner`/`chatTurns`, duplicated `transcriptMatchesTargetTerm` bypassing KMP `WordCheckEvaluator`, `*FigmaArena` function names, and `exact Shot 2 feel!` / `Figma xxx:yyy` / `M9-T*` narration comments.
