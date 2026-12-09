# Wordway UI Kit — Cross-Platform Custom Design System Spec

> **Source of Truth** for Android (`mobile/androidApp/src/main/kotlin/com/wordway/android/ui/`) and iOS (`mobile/iosApp/WordwayApp/WordwayTheme.swift`).
>
> **Architecture Alignment**: Preserves `ADR-0001` (parallel native Compose + SwiftUI shells over KMP `shared`), `GLOSSARY.md` ubiquitous vocabulary, and WCAG 2.2 AA/AAA contrast guarantees (`docs/design/ui-ux-craft-research.md`).

---

## 1. Visual Material: "Tactile Crisp" (Zero Material 3 / Zero Stock UIKit)

Wordway uses a single, self-contained visual material across Android and iOS so neither platform leaks generic system chrome:

- **No platform widget kits**:
  - Android UI screens import **zero** `androidx.compose.material3.*` widgets — every control is built on `compose.foundation` (`BasicText`, `BasicTextField`, `Box`, `Canvas`, `Dialog`) + `CompositionLocal` `WordwayDesign`.
  - iOS UI screens replace `.textFieldStyle(.roundedBorder)`, stock `Toggle`, stock `Picker`/`.segmented`, stock `ProgressView`, stock `Link`, and system `.alert` with custom SwiftUI components (`WordwayGhostButton` + `openURL`, etc.) matching the exact geometry below.
- **Crisp Borders + Hard 3D Lips (No Blurry Drop Shadows)**:
  - Canvas background: `CanvasCream #FBF8F3` (or `CameraDark #14110F` on the live Camera tab).
  - Passive content containers: `SurfaceElevated #FFFDF9`, `1.5dp/pt` crisp hairline `#E5DDD2`, `0dp` blur shadow.
  - Interactive cards, tiles, and buttons: `SurfaceElevated` or semantic fill + **`1.5–2.0dp/pt` crisp outline** + **`3–4dp/pt` solid darker bottom 3D lip** that depresses downward on press (`80ms` ease-out + platform haptic).
- **Concentric Corner Geometry**: `r_inner = max(0, r_outer - padding)` everywhere:
  - Modal dialog: `28` outer / `16` buttons
  - Hero / Review card: `24–28` outer / `12–16` inner photo & wells
  - Standard card / input: `16–20` outer / `12` inner items
  - Docked bottom nav bar (`WordwayBottomNavBar` / `WordwayBottomTabBar`): edge-to-edge bar (`64dp/pt` base height above safe area, `2dp/pt` top border), `14dp/pt` rounded-square active tiles (`2dp/pt` border), and a raised **`54×54 dp/pt` burnt-orange 3D `Chụp` hero button protruding `17 dp/pt`** above the bar border (`ADR-0013`), with all 5 tab labels aligned on one horizontal baseline (`9dp/pt` above safe area).

---

## 2. Color & Typography Tokens

### Palette (All Text Pairs ≥ WCAG 2.2 AA)
| Token | Hex | Lip / Companion | Role |
| :--- | :---: | :---: | :--- |
| `CanvasCream` | `#FBF8F3` | — | Primary warm screen canvas |
| `SurfaceElevated` | `#FFFDF9` | `BorderCrisp #E5DDD2` / `LipNeutral #DDD2C5` | Crisp elevated cards, inputs, sheets, docked nav |
| `SurfaceTonal` | `#FFF4E8` | `BorderTonal #F2DFC8` | Tonal wells, progress tracks, soft chips |
| `SurfaceWarmActive` | `#FFE6CF` | `ActionOrangeInk #B34700` (`4.58:1`) | Active nav tile, selected chips |
| `SurfaceMuted` | `#F4ECE2` | — | Disabled faces, quiet ghost hover |
| `StackPeekMid / Back` | `#F5EDE3 / #EDE3D6` | `#E5DDD2` | Neutral Discover deck layers |
| `InkPrimary / Secondary / Tertiary` | `#211B18 / #524A44 / #6E655E` | — | `16.74:1` / `8.54:1` / `5.61:1` on `#FFFDF9` |
| `InkPlaceholder` | `#766D65` | `FontWeight.Normal` | Input placeholder ink (`4.76:1` on `#FAF7F2` and `5.00:1` on `#FFFDF9`, passing WCAG 2.2 AA `≥ 4.5:1` while visibly lighter than `#1E1B18` typed text) |
| `BrandTangerine` | `#FF9D4D` | Lip `#D6711C`, Border `#E58335` | Playful primary CTA face with dark ink `#211B18` (`8.25:1`) |
| `ActionOrangePrimary` | `#C24E00` | Lip `#9A3B00` | White-ink primary CTA (`4.79:1`), focused input border |
| `ActionGreenPrimary` | `#24783C` | Lip `#1B5E2F`, Soft `#E7F5EC` | Success CTA (`5.49:1`), mastery, active toggle |
| `DangerPrimary` | `#C43327` | Lip `#9B241A`, Soft `#FDECEC`, Ink `#B42318` | Destructive confirm (`5.45:1`), error states |
| `PAM 3-Band` | Good `#1E6B35/#E7F5EC` · Close `#8C4A00/#FFF3DB` · Retry `#B42318/#FDECEC` | Icon + color | Strictly 3 qualitative Bands (`Tốt / Gần đúng / Cần luyện`) |
| `CameraDark` | `#14110F` | Glass `#14110F @ 60%`, Stroke `#FFFFFF @ 18%` | Edge-to-edge camera viewfinder & photo bottom scrims |

### Bundled Typefaces (SIL OFL 1.1, Full Vietnamese `Ắ ế ữ ộ ẳ` Coverage)
- **Display & Button Labels**: **Nunito** (`Bold 700`, `ExtraBold 800`) — rounded, friendly, Duolingo-grade punch.
- **Body, Bilingual Glosses & Labels**: **Be Vietnam Pro** (Android bundles `Regular 400`, `Medium 500`, `SemiBold 600`, `Bold 700`; iOS bundles the 2 rendered weights `Regular 400`, `SemiBold 600` matching `mobile/iosApp/project.yml` and `mobile/iosApp/README.md`) — native Vietnamese diacritic vertical metrics, `1.50–1.57×` body leading, `11sp/pt` minimum floor, `tnum`/`.monospacedDigit()` on every numeral, never `ALL CAPS` on Vietnamese text.

---

## 3. Custom Component Inventory (8 Replaced System Groups)

| Component | Replaces | Anatomy & Interaction Spec |
| :--- | :--- | :--- |
| **`WordwayTextField`** | M3 `OutlinedTextField` / SwiftUI `.roundedBorder` | Clean external top label (`13sp SemiBold`), `52dp` warm-white box (`16dp` radius), `1.5dp` `#D9CFC4` rest border → `2.0dp` `#C24E00` focused border + subtle `#FFF4E8` tint, comfortable `14dp` horizontal padding, clear placeholder `InkPlaceholder #766D65` (`FontWeight.Normal`, WCAG 2.2 AA `≥ 4.76:1`). |
| **`WordwayToggle`** | M3 `Switch` / iOS stock `Toggle` | `54×32dp` rounded pill track (`#E5DDD2` off with `#D5C9BC` top inset rim, `#24783C` on with `#1B5E2F` rim), `24dp` crisp `#FFFDF9` circular thumb with `2dp` bottom lip sliding smoothly (`160ms` spring) + selection haptic. |
| **`WordwayCheckbox`** | M3 `Checkbox` | `26×26dp` tactile rounded square (`8dp` radius, `2dp` `#C9BEB2` border + `2dp` bottom lip unchecked; `#24783C` fill + `#1B5E2F` lip + white vector checkmark checked), wrapped in `48dp` row touch target. |
| **`WordwayProgressBar`** | M3 `LinearProgressIndicator` / iOS `ProgressView` | `12dp` chunky pill track (`#F0E6DA` with subtle `1dp` `#E5DDD2` border), animated fill bar (`#FF9D4D` or `#24783C`) with a **`3dp` translucent white glossy highlight stripe** along the upper edge (classic Duolingo candy bar). |
| **`WordwayDialog`** | M3 `AlertDialog` / iOS `.alert` | Full-screen `#14110F @ 52%` scrim + centered `#FFFDF9` modal (`28dp` radius, `2dp` `#E5DDD2` border, `5dp` `#DDD2C5` bottom lip, `22dp` padding), bold `Nunito` title, `Be Vietnam Pro` body, and tactile `WordwayPrimaryButton` + `WordwaySecondaryButton` / `WordwayGhostButton` footer. |
| **`WordwaySegmentedBar`** | iOS `.segmented` `Picker` | `48dp` `#F2E9DF` outer pill (`18dp` radius, `1.5dp` `#E5DDD2` border, `4dp` padding) holding crisp `#FFFDF9` active tab (`14dp` concentric radius, `2dp` `#DDD2C5` bottom lip) with `#C24E00` bold ink vs `#524A44` inactive ink. |
| **`WordwayPrimaryButton` / `Secondary` / `TonalChip` / `Ghost`** | M3 `Button` / `OutlinedButton` / `TextButton` | 4-tier hierarchy: `50dp + 4dp` 3D lip (`+3dp` press depression), `46dp + 3dp` secondary lip, `38dp+` bordered tonal pill chip, `44dp+` ghost touch target. |
| **`WordwayIcon` & Multi-Tone Vectors** | Unicode `♪ ★ ✓ ←` & mixed SF/Canvas icons | Unified geometric vector icon set (`2.2dp` rounded stroke, `Round` cap & join) covering `Home`, `Library`, `Camera`, `Gamepad`, `Sparkle`, `Settings`, `Speaker`, `Mic`, `Photo`, `Star`, `Check`, `Back`, `Forward`, `Plus`, `Trash`, `Share`, `Flag`, `Refresh`, `Hint`, `Close`, `ChatBubble`, `Edit`, `Keyboard`, `Heart`, `Search`, and `Globe` (`GLOBE` / `.globe` — thin-stroked outlined globe for Home's native-scale status pill `EN · A1` / `JA · N5` / `KO · TOPIK 1` on both Android and iOS); plus 5 chunky multi-tone `26dp/pt` bottom-bar icons (`WordwayTabHomeIcon`, `WordwayTabReviewIcon`, `WordwayTabCameraIcon`, `WordwayTabMomentsIcon`, `WordwayTabSettingsIcon`), `WordwayFlameIcon`, and authentic 4-color `WordwayGoogleLogoIcon` (`#4285F4`, `#34A853`, `#FBBC05`, `#EA4335`). |
| **`WordwayBottomNavBar` / `WordwayBottomTabBar`** | M3 `NavigationBar` / stock iOS `TabView` bar | Duolingo-inspired edge-to-edge docked bottom bar (`2dp/pt` top divider border, `64dp/pt` base height above safe area, `SurfaceElevated` on light tabs / translucent dark-glass `#14100D @ 90–92%` on Camera) across 5 tabs when `enableMoments == true` (`Trang chủ · Học tập · Chụp · Moments · Cài đặt`) or 4 tabs when `enableMoments == false` (`Trang chủ · Học tập · Chụp · Cài đặt`), spotlighting **`Chụp`** as an elevated **`54×54 dp/pt` burnt-orange 3D focal hero button protruding `17 dp/pt`** above the top border with a crisp `28 dp/pt` white camera glyph (`WordwayNavigationPolicy.CAMERA_HERO_BUTTON_SIZE_DP` / `WordwayHeroCameraButtonStyle`, `ADR-0013`), paired with chunky multi-tone icons, `14dp/pt` rounded-square active tiles (`2dp/pt` border + `1.08×` spring pop) on sibling tabs, and all 5 tab labels aligned on one horizontal baseline (`9dp/pt` above safe area). |

---

## 4. Edge-to-Edge Window Hygiene & Docked Bottom Navigation Bar
- **Android**: `MainActivity` invokes `enableEdgeToEdge()` with transparent status and navigation bars; system bar icon polarity adapts cleanly to `CanvasCream` (light bars) vs `CameraDark` (dark bars). `WordwayBottomNavBar` docks edge-to-edge with `navigationBarsPadding()` inside the `64dp` bar container (plus `17dp` unclipped top headroom for the `54×54dp` burnt-orange `Chụp` hero button with `28dp` white camera glyph and all 5 tab labels aligned `9dp` above the safe area, `ADR-0013`) and adapts to translucent dark glass (`#14100D @ 90%`, `White @ 14%` `2dp` top border) on the live Camera stage.
- **iOS**: Root `ZStack` fills full safe-area background (`CanvasCream` / `CameraDark`) and docks `WordwayBottomTabBar` edge-to-edge (`64pt` base height + `.ignoresSafeArea(edges: .bottom)`, `2pt` top border, dark-glass Camera adaptation, and the elevated `54×54pt` burnt-orange `Chụp` hero button protruding `17pt` via `WordwayHeroCameraButtonStyle` with all 5 tab labels aligned on one horizontal baseline `9pt` above safe area, `ADR-0013`) across 5 tabs (`Trang chủ · Học tập · Chụp · Moments · Cài đặt`) when `enableMoments == true`, or 4 tabs (`Trang chủ · Học tập · Chụp · Cài đặt`) when `enableMoments == false` without relocating `Trò chơi` (`ADR-0012`).
- **Focus Hiding Rules**: The docked bottom bar stays visible on idle Camera and unfocused `Nhập` (`AskInputStyle.TEXT`), and hides automatically on active Camera results, thinking overlay, open IME/keyboard, modal sheets, focused Review sessions, active Minigame rounds, and the full-screen pre-onboarding Moments Auth overlay. `Cài đặt` lives permanently in Slot 5 (removing Home's duplicate gear icon and Settings modal overlay).


## 5. Storybook Living Layer (Figma-Inspired Delight & Motion)

Implemented symmetrically in `WordwayLivingKit.kt` (Android) and `WordwayLivingKit.swift` (iOS) while preserving 0% Material 3 / 0% stock UIKit controls and WCAG 2.2 AA/AAA contrast:

- **11 Bundled Bé Cam Mascot Poses** (transparent high-res PNGs in `mobile/androidApp/src/main/res/drawable-nodpi/` & `mobile/iosApp/WordwayApp/Assets/`):
  - `mascot_cards.png` (holding camera & word flashcards — Play Hub, Collection Empty, Moments)
  - `mascot_headphones.png` (wearing headphones — Listen & Pick prompts)
  - `mascot_mic.png` (holding microphone — voice Ask stage & pronunciation prompts)
  - `mascot_camera.png` (winking with camera — Camera studio empty state & Home empty state)
  - `mascot_book.png` (reading green book — Home Hero Progress Card split retention panel & Review completion)
  - `mascot_arcade.png`, `mascot_celebrate.png`, `mascot_friends.png`, `mascot_explore.png`, `mascot_thinking.png`, `mascot_wave_bye.png` (Play Hub minigames, celebrations, Circle, Discover, sticker cutout thinking state, and account sign-off)
- **Living Scenery & Micro-Delight Primitives**:
  - `WordwaySceneryBackdrop`: pastel corner blobs (`#FFF0C7`, `#DCECC4`, `#FFDFC2`), twinkling 4-point gold stars, and layered sunlit meadow hills (`#D5E69C`, `#A9CC64`, `#7DAE44`) with animated swaying sprouts on Home, Onboarding, Completion Celebration, and Minigame screens.
  - `WordwayPulsingOrb` (concentric pulsing orange Speaker/Mic buttons), **`WordwaySpeakerGlyph`** (Android draw-phase-only `drawBehind` pulse ring) / **`WordwayTtsPulseRing`** (iOS Reduce-Motion-aware pulse ring overlay) driven by `TtsPlaybackState.isSynthesizing` & `activeUtteranceKey` across Ask, Collection, Review, Play, Moments, and Settings (`ADR-0014`), `WordwayTurtleSlowButton` (`0.75x` slow playback across Listen, Review & Ask), `WordwayOrangeCardBack` (winking tangerine tiles for Memory Flip), `WordwayCelebrationBurst` (confetti sparkle burst on correct answers, card saves & session completions), `WordwayPhotoVisual` warm single-letter monogram tile fallback for photo-less cards (backed by shared KMP `WordwayUiTextFormatters.monogramInitialFor`), and `WordwayThinkingSphereOverlay` (centered 60 fps 3D Fibonacci pinpoint dotted-sphere particle orb rendering **144** perspective-projected warm-palette dots at `~104dp/pt` radius, `1.5–3.2dp/pt` front core, soft glow `≤ 0.22` alpha, sorted back-to-front via `projectFibonacciSphereDots` / `IosFibonacciSphereProjector`, rendered strictly in the draw phase with pre-allocated scratch buffers on Android and shader-free flat alpha discs + 64-entry LUT on iOS for zero per-frame dot/gradient allocations, with breathing wave motion and time-invariant Reduce Motion static fallback during Ask inference, `ADR-0013`, `ADR-0014`).

---

## 6. Guided UX Flows, 3-Style Camera `AskInputStyle`, Moments Auth & Learning Loops

### 6.1 Camera 3-Style `AskInputStyle` (`Chụp` · `Nói` · `Nhập`), Zero-Flash Preview, 3D Dotted-Sphere Thinking Orb & 2-Action Result (`ADR-0012`, `ADR-0013`, `ADR-0014`)
- **Unified Full-Bleed Dark Stage (`AskScreen` / `WordwayAskTabView`)**:
  - Single edge-to-edge `CameraDark` viewfinder stage anchored by a fixed top glass bar displaying `ProcessingMode` (`Chế độ xử lý`: `Ngoại tuyến` / `Đám mây`), `Persona` chip, active native-scale `Track` pill (`EN · A2`, `JA · N4`, `KO · TOPIK 2`), and `QueuedAsk` drain badge (on both Android and iOS when offline Cloud asks are queued). All legacy `Scenario` (`Hội thoại tình huống`) session chrome is completely removed (`ADR-0013`).
  - **Zero-Flash TextureView & Frame-0 Snapshot (`ADR-0014`)**: Android configures CameraX `PreviewView` in `ImplementationMode.COMPATIBLE` (`TextureView`), captures an immediate Frame-0 RAM snapshot via `capturePreviewSnapshotBitmap()` on shutter tap, keeps CameraX mounted beneath thinking/result overlays (unbinding only on tab exit), never flashes `StudioCameraFallbackBackdrop` while a photo or live camera is active, and locks the Camera bottom nav bar synchronously to dark glass (with Frame-0 `IosAsyncImageCache` pre-population and dark-bar parity on iOS).
  - **Z-Order Permission Guard & Retained Reticle**: When camera permission is missing or denied, the viewfinder permission CTA takes strict priority and suppresses the offline `ModelPack` download card so it never occludes the permission button. The dashed live viewfinder reticle stays visible across `Chụp`, `Nói`, and `Nhập` while no result or thinking overlay covers the frame.
  - **Stationary 3-Style Selector (`AskInputStyle`: `PHOTO` · `VOICE` · `TEXT` — `Chụp` · `Nói` · `Nhập`)**: Anchored at a consistent vertical dock position across all 3 styles (preserving `ProcessingMode` / `Chế độ xử lý` as the sole `*Mode` concept per `GLOSSARY.md`):
    - **`Chụp` (`PHOTO`)**: `[Thư viện] [78–80dp Double-Ring Shutter] [symmetric spacer]`. Tapping Shutter or picking a gallery `Photo` triggers immediate visual inference.
    - **`Nói` (`VOICE`)**: `[Thư viện] [78–80dp Mic CTA] [symmetric spacer]`. Captures and anchors the live camera frame *before* starting ASR (or reuses an anchored gallery `Photo`) so phone movement cannot blur the capture; on Android, offline ONNX ASR (`Zipformer-vi` / `Whisper-base`) runs with real-time RMS-VAD silence auto-endpointing (`RmsVadEndpointDetector`) and auto-submits `(Photo + transcript)` on endpoint/stop (`ADR-0013`).
    - **`Nhập` (`TEXT`)**: Renders a **dark-glass unified inline composer** (`#1A1512 @ 85–86%`, `White @ 16%` border, `#FBF8F3` cream ink) matching the dark-glass chrome of `Chụp` and `Nói`, containing a `48dp/pt` photo thumbnail preview (attaching the anchored `Photo` or capturing the live frame on submit) with a `×` detach button for text-only questions, quick gallery picker, and dark-glass Vietnamese prompt chips.
  - **3D Fibonacci Dotted-Sphere Thinking Orb & Model-Agnostic Live `ThinkingStage` (`WordwayThinkingSphereOverlay`, `ADR-0013`, `ADR-0014`)**: While on-device AI or Cloud processes a photo or question, a centered 60 fps 3D spherical dotted-particle orb renders **144 golden-angle Fibonacci lattice pinpoint dots** (`~104dp/pt` radius, `1.5–3.2dp/pt` front core, soft glow `≤ 0.22` alpha) strictly in the draw phase with pre-allocated scratch buffers / shader-free flat glow discs (zero per-frame dot or gradient allocations), sorted back-to-front by normalized depth and falling back to a time-invariant static 3D sphere when OS Reduce Motion is enabled. Centered live Vietnamese status lines come from real KMP `ThinkingStage` emissions (`PREPARING_MEDIA`, `RUNNING_ON_DEVICE`, `CONTACTING_CLOUD`, `OBJECT_DETECTED`, `BUILDING_CARDS`) with **model-agnostic copy** (`"Đang phân tích ảnh trên máy..."`, `"Đang suy nghĩ trên máy..."` — zero `"Gemma 4"` brand leakage outside legal license notices), paired with a clean bottom `"Hủy"` button.
  - **Streamlined 1-Card, 2-Action Ask Result (`ADR-0012`, `ADR-0013`, `ADR-0014`)**: Ask results collapse into one crisp Tactile Crisp `SurfaceElevated` vocabulary card (tap photo thumbnail to adjust crop or cut out an `ObjectSticker`, optional multi-candidate selector chips when multiple objects are recognized, Term + IPA + native-scale difficulty chip + inline `🔊`/`0.75x` audio buttons with live `WordwaySpeakerGlyph` / `WordwayTtsPulseRing` synthesizing feedback and single-flight generation cancellation, Sense, bilingual example) pinned above strictly two bottom actions: **`"Hỏi ảnh mới"`** and **`"Lưu vào Bộ thẻ"`** (switching to **`"✓ Đã lưu"`** after saving). The docked bottom navigation bar remains visible on idle Camera and unfocused `Nhập` (hiding only when the keyboard/IME opens, thinking/result overlay appears, or a modal sheet opens).

### 6.2 7/8-Step First-Run Onboarding & Non-Destructive Pre-Onboarding Auth Overlay (`OnboardingFlowScreen` / `WordwayOnboardingView`)
- Driven by `onboarding_completed` (`3.sqm` backfills existing devices with an active `Track` to `1` so upgrades skip re-onboarding while fresh installs start at `0`), replacing silent default `EN / A2` creation.
- One-decision-per-screen `CanvasCream` wizard (< 60s) featuring a glossy 3D top progress bar (`1/7`–`7/7` when `enableMoments == false`, or `1/8`–`8/8` when `enableMoments == true`), Bé Cam poses with speech bubbles, and full-width 3D tactile selection cards:
  1. **Welcome**: Bé Cam greeting + `ww_onboarding_welcome.wav` jingle + optional upbeat BGM; when `enableMoments == true`, adds a returning-user ghost shortcut `"Đã có tài khoản? Đăng nhập"` opening the non-destructive pre-onboarding Moments Auth overlay.
  2. **Target Language**: `Ngôn ngữ gốc: Tiếng Việt` badge + strictly **4 verified v1.0 selectable target languages** (`EN`, `JA`, `KO`, `FR` via `supportedV1TargetLanguages` / `supportedV1Languages`; hiding unsupported `ZH` from v1.0 UI while preserving wire/DB compatibility per `ADR-0014`).
  3. **Level**: Dedicated single-decision cards displaying each language's **native proficiency scale** mapped from canonical `Level` (`A1`–`C1`) via `ProficiencyScale` / `IosProficiencyScale` (**CEFR** `A1–C1` for `EN`/`FR`, **JLPT** `N5–N1` for `JA`, **TOPIK** `TOPIK 1–TOPIK 5–6` for `KO`, `ADR-0014`) with 5-bar signal strength icons.
  4. **Tutor Persona**: Dedicated single-decision `Persona` cards (`Bạn học` / `Huấn luyện viên` / `Du lịch`).
  5. **Daily Goal**: `5`, `10` (recommended), `15`, `20 phút / ngày` tactile cards.
  6. **Permission Pre-Primers**: Clear Vietnamese explanations and direct grant triggers for Camera and Microphone/Speech before OS prompts, with a non-blocking skip path.
  7. **Non-Blocking AI & Offline Speech Setup (`AI_SETUP`, `ADR-0013`, `ADR-0014`)**: Device-tier recommended core offline `ModelPack` card badged `"Khuyên dùng cho máy này"` paired directly with the **`"Giọng nói ngoại tuyến (TTS & ASR)"`** section offering 1-tap direct-HF downloads for `Supertonic 3` TTS (`vi/en/ja/ko/fr`), `Zipformer-vi` ASR, and optional `Whisper-base` multilingual ASR (enabling offline `SayTheWord` pronunciation checks across `EN/JA/KO/FR`), with optional non-blocking skip / Cloud continuation (terminal `"Bắt đầu học ngay"` when `enableMoments == false`, or `"Tiếp tục"` when `enableMoments == true`).
  8. **Optional Account Fork (`AccountChoice`, gated on `enableMoments == true`, preserving `ADR-0004` & `ADR-0012`)**: Clean 2-card choice presenting **"Chạy ngoại tuyến ngay"** (full local offline learning without sign-up) vs. **"Tạo tài khoản Moments"** (friend widget & social circle), paired with `"Đã có tài khoản? Đăng nhập"`.
- **Non-Destructive Pre-Onboarding Auth Overlay (`ADR-0012`)**: Opening sign-in/sign-up from Onboarding mounts the unified Moments Auth canvas as a full-screen overlay (bottom nav hidden, top-left **`← Quay lại`** button, Android hardware `BackHandler`, iOS `IosPreOnboardingAuthFlow`) **without** calling `completeOnboarding(...)` until auth succeeds; navigating back restores the exact active Onboarding step and every draft selection (`targetLanguage`, `level`, `persona`, `dailyGoalMinutes`).

### 6.3 Duolingo-Style Completion Celebration (`CompletionCelebrationScreen` / `WordwayCompletionCelebrationView`)
- Grounded in `docs/design/references/duolingo/language-lesson/16.png` and shared `LearningSessionSummary`, displayed at the end of Review sessions and Minigame rounds:
  - Bé Cam `CELEBRATE` pose framed by firework rays + `WordwayCelebrationBurst` confetti on `CanvasCream`.
  - Streak pill (`Chuỗi N ngày học`) + 3 colored-cap stat cards (`XP`, `Thời gian`, `Chính xác`) with tabular numerals (`tnum` / `.monospacedDigit()`).
  - Plays `ww_lesson_fanfare.wav` (2–3s) + success haptic while pausing BGM, anchored by a full-width 3D green `"Tiếp tục"` CTA.

### 6.4 Celebratory Audio, Gapless Hardware BGM & Soft TTS Ducking
- **9 Royalty-Free Bundled WAV Assets (`< 500 KiB` per platform)**: Generated deterministically by `scripts/generate-sound-assets.py` into `mobile/androidApp/src/main/res/raw/` and `mobile/iosApp/WordwayApp/Resources/Sounds/` (`ww_tap.wav`, `ww_correct_1..3.wav`, `ww_wrong_soft.wav`, `ww_card_saved.wav`, `ww_onboarding_welcome.wav`, `ww_lesson_fanfare.wav`, `ww_upbeat_bgm_loop.wav` — an 8-bar ~13.7s seamless wraparound loop with zero boundary fade seam).
- **Gapless BGM, Static `AudioTrack` Fix, Audible Gain & Soft TTS Ducking (`ADR-0011`, `ADR-0013`)**: Coordinated via KMP `SoundEffectsPort` + `AudioFeedbackCoordinator` (respecting persisted `soundEffectsEnabled`, `backgroundMusicEnabled`, and `hapticsEnabled`, scoped to Onboarding and active Minigames):
  - Android plays `ww_upbeat_bgm_loop.wav` through hardware static `AudioTrack` (`MODE_STATIC` + `setLoopPoints(0, totalFrames, -1)` via `parseWavPcm`) following the exact AOSP static lifecycle (`STATE_NO_STATIC_DATA` accepted before `write()`, checking `STATE_UNINITIALIZED` prior to write and `STATE_INITIALIZED` after writing all PCM bytes, with clean recovery if a paused track stalls on resume); iOS loops via `AVAudioPlayer` (`numberOfLoops = -1`) with smooth volume fades.
  - Default BGM volume is set to an audible **`0.45`** across Android and iOS, continuously soft-ducking to **`0.10` (~22% of active gain)** during TTS pronunciation without stopping; during Microphone ASR or fanfare/backgrounding, BGM pauses cleanly and restores automatically when returning to foreground (`setAppForeground` in `MainActivity` / `WordwayApp`). Paired with platform causal haptics (`CONFIRM`/`REJECT`/`CLOCK_TICK` on Android; `UINotificationFeedbackGenerator` `.success`/`.warning`/`.error` on iOS).

### 6.5 5-Group Settings Parity (`PacksAndSettingsScreen` / `PacksSettingsTabView`)
- Identical 5-group structure across Android and iOS:
  1. **`Học tập`**: `Ngôn ngữ gốc: Tiếng Việt`, wrapped **4 v1.0 language chips** (`EN`, `JA`, `KO`, `FR` via `supportedV1TargetLanguages`, no horizontal clipping), native-scale `Level` selector (`CEFR A1–C1`, `JLPT N5–N1`, `TOPIK 1–TOPIK 5–6` via `ProficiencyScale` + `updateTrackLevel`, `ADR-0014`), `Persona`, and daily goal (`5/10/15/20 phút`).
  2. **`Âm thanh & Trải nghiệm`**: Sound effects, background music, haptics (`setAudioPreferences`), TTS auto-play, TTS speed (`0.75×`/`1.0×`/`1.25×`), `HandsFree` (`Rảnh tay`), and auto-save cards.
  3. **`AI & Gói ngoại tuyến`**: `Chế độ xử lý` (`ProcessingMode`: `Ngoại tuyến` / `AI đám mây`), explicit `withdrawCloudConsent` on both OSes, `BatterySaver` (`Tiết kiệm pin`), unified cellular download toggle (`4G/5G`), friendly offline `ModelPack` cards badged `"Khuyên dùng cho máy này"` by `DeviceTier`, and `"Gói giọng nói ngoại tuyến (ONNX)"` presenting the 3 direct-HF `MULTI_FILE_MANIFEST` speech packs (`Supertonic 3` with `OptLevel.ALL_OPT` + `XNNPACK` + LRU PCM cache + adaptive 3/5-step diffusion + CJK punctuation chunking + `> 6 GB RAM` retention across `vi/en/ja/ko/fr`, `Zipformer-vi`, and `Whisper-base`, with `VieNeu-TTS` removed from mobile per `ADR-0013` & `ADR-0014`), automatic TTS activation upon download, and an inline **`"Nghe thử"`** verification button with live synthesizing feedback (`"Đang tổng hợp..."`).
  4. **`Moments & Quyền riêng tư`**: Optional `Moments` entry (when enabled) + Camera and Microphone permission status/actions.
  5. **`Thông tin & Pháp lý`**: Version badge, AI learning disclaimer, Open Source & Model licenses sheet, Privacy Policy / Terms buttons (`WordwayGhostButton` + `openURL` on iOS, zero stock `Link`), plus a collapsed-by-default `Chẩn đoán thiết bị (Nâng cao)` drawer for RAM/TTFT/tok/s telemetry and offline benchmarking.

### 6.6 Two-Pattern Storybook Modals
- **Pattern A — `WordwayBottomSheet` / `WordwayBottomSheetOverlay`**: Full-overlay draggable Storybook bottom sheet (covers docked bottom nav, pastel emblem header + circular `×` close button, IME-aware scroll body, sticky footer) for forms & pickers (*Tự tạo thẻ mới*, *Tạo chuyến đi mới*, *Đổi ảnh thẻ*, *Cắt lại vật thể*, *Giấy phép mã nguồn mở*).
- **Pattern B — `WordwayDialog` / `WordwayDialogOverlay`**: Spring-animated Storybook floating modal with pastel emblem header + `×` button, structured comparison/privacy highlight box, and balanced horizontal tactile buttons for short confirmations (*Từ trùng lặp*, *Bật AI đám mây?*, *Chưa kết nối Wi-Fi*).
- **Brand Text Selection Tint**: Android `LocalTextSelectionColors` and iOS `.tint(WordwayColors.actionOrangePrimary)` replace default system blue selection handles/cursors globally.

### 6.7 Unified Single-Screen Moments Auth (`MomentsScreen` / `WordwayMomentsTabView`, `ADR-0012`)
- Renders directly on `CanvasCream` without redundant nested card wrappers, split Sign-Up/Sign-In tabs, or manual Date of Birth / 16+ forms:
  - Optional top-left **`← Quay lại`** pill when presented as the full-screen pre-onboarding auth overlay.
  - Hero header (`"Đăng nhập hoặc tạo Moments"`) backed by atomic find-or-create on `POST /api/moments/v1/sessions` (signs in returning Accounts or provisions new Accounts seamlessly in one step).
  - **Email OTP Always Visible at Top**: `"Email của bạn"` input + inline `"Gửi mã"` cooldown button, 6-digit OTP input, and primary **`"Tiếp tục"`** CTA.
  - **Horizontal `"— hoặc —"` Divider** separating Email OTP from tactile social sign-in buttons:
    - Crisp white 3D Google Sign-In button (`WordwayGoogleSignInButton` / `MomentsAuthProviderButton`) featuring the authentic 4-color Google `"G"` vector (`WordwayGoogleLogoIcon`).
    - Paired on iOS with an equal-prominence dark 3D Sign in with Apple (`apple.logo`) button per Apple Guideline 4.8 (Apple Sign-In omitted on Android).

### 6.8 Learning Hub (`Học tập`), Compact Card Detail Photo/Sticker Editing & Persisted XP Home (`ADR-0012`, `ADR-0013`)
- **Unified `Học tập` Hub (Slot 2 — 3-Segment Header: `Bộ thẻ` | `Ôn tập` | `Trò chơi`)**:
  - Hosts `Bộ thẻ` (`CollectionScreen` / `CollectionTabView`), `Ôn tập` (`ReviewScreen` / `ReviewTabView`), and `Trò chơi` (`ProgressAndPlayScreen` / `PlayTabView` — 7 real-photo Minigames with zero `Scenario` / `"Hội thoại tình huống"` UI per `ADR-0013`) under one crisp `WordwaySegmentedBar` header.
  - Active FSRS Review sessions and active Minigame rounds automatically hide both the `Học tập` segmented header and the docked bottom bar, replacing them with a focused lesson chrome (`44dp/pt` `×` exit button + glossy 3D `WordwayProgressBar` + tabular `N/Total` counter).
  - Standard minigame rounds (`Listen & Pick`, `Picture Match`, `Say the Word`, `Memory Flip`, `Letter Scramble`, `Fill in the Blank`, `Object Hunt`) reveal a full-width sticky bottom feedback tray (`ActionGreenSoft` `"Đúng rồi!"` + `+XP` pill or `DangerSoft` `"Chưa chính xác"` + correct term/sense + `"Tiếp tục"` CTA); timed `Arcade Blitz` omits the blocking tray to preserve rapid countdown cadence.
- **Compact Horizontal Hero Card Detail & In-Place Photo / `ObjectSticker` Editing (`CollectionScreen` / `WordwayTabsView`, `ADR-0013`)**:
  - Uses a compact `96×96 dp/pt` square thumbnail/`ObjectSticker` hero (tap to inspect full-screen via `CardPhotoZoomOverlay` on Android / `WordwayPhotoZoomLightbox` on iOS) paired with an inline **`"Đổi ảnh"`** action (Edit current photo / Pick from Gallery / Capture new photo) launching `WordwayPhotoCropSheet` with both circular crop (`"Cắt ảnh tròn"`) and transparent die-cut **`"Tách nhãn dán vật thể"`** (`AndroidMagicTouchStickerProcessor` / `IosMagicTouchStickerProcessor`) parity across Android and iOS, persisting immediately as the Card cover via `addPhotoToCard(..., setAsCover = true)`.
  - Sits beside Term, IPA, `partOfSpeech`, native-scale `difficulty` chip (`A1–C2` / `N5–N1+` / `TOPIK 1–6` via `ProficiencyScale`, `ADR-0014`), Mastery pill, and inline audio buttons (`🔊` + `0.75x` with live `WordwaySpeakerGlyph` / `WordwayTtsPulseRing` feedback), followed by Sense, bilingual example, FSRS recall schedule summary, and unified `"Xóa thẻ"` + `"Gửi bạn"` / `"Đóng"` footer parity on both platforms (removing iOS's rigid `420 pt` sheet height cap).
- **Home Top Status Strip, Persisted XP Levels & Dynamic Native-Scale Tiered Milestones (`HomeScreen` / `HomeTabView`)**:
  - Clean top status strip (native-scale `Track` badge e.g. `EN · A1`, `JA · N5`, `KO · TOPIK 1` with thin-stroked outlined `GLOBE` / `.globe` icon + `WordwayFlameIcon` streak pill + `dailyGoalMinutes`-driven daily goal pill — zero duplicate Settings gear button). Photo-less cards in `"Vừa học gần đây"` and `Bộ thẻ` fall back to a warm single-letter monogram tile via shared KMP `monogramInitialFor`.
  - `"Cột mốc cá nhân"` displays the learner's persisted cumulative **`XpProgress`** (`Cấp N · X/Y XP`, `100 × L` XP per level persisted via SQLDelight `5.sqm`) alongside the learner's active native-scale `Track.level` (`CEFR`/`JLPT`/`TOPIK`, eliminating the conflicting `Pre-A1 – A1` estimate), with 4 self-advancing tiered milestones aligned to `Track.level` (`Từ đã thuộc (N5)`, `Từ đã thuộc (TOPIK 1)`, etc.; targets `A1: 100`, `A2: 350`, `B1: 800`, `B2: 1600`, `C1: 3000`) so counters never overflow (`25/10`).
