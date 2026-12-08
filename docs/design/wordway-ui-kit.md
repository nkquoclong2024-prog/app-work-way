# Wordway UI Kit — Cross-Platform Custom Design System Spec

> **Source of Truth** for Android (`mobile/androidApp/src/main/kotlin/com/wordway/android/ui/`) and iOS (`mobile/iosApp/WordwayApp/WordwayTheme.swift`).
>
> **Architecture Alignment**: Preserves `ADR-0001` (parallel native Compose + SwiftUI shells over KMP `shared`), `GLOSSARY.md` ubiquitous vocabulary, and WCAG 2.2 AA/AAA contrast guarantees (`docs/design/ui-ux-craft-research.md`).

---

## 1. Visual Material: "Tactile Crisp" (Zero Material 3 / Zero Stock UIKit)

Wordway uses a single, self-contained visual material across Android and iOS so neither platform leaks generic system chrome:

- **No platform widget kits**:
  - Android UI screens import **zero** `androidx.compose.material3.*` widgets — every control is built on `compose.foundation` (`BasicText`, `BasicTextField`, `Box`, `Canvas`, `Dialog`) + `CompositionLocal` `WordwayDesign`.
  - iOS UI screens replace `.textFieldStyle(.roundedBorder)`, stock `Toggle`, stock `Picker`/`.segmented`, stock `ProgressView`, and system `.alert` with custom SwiftUI components matching the exact geometry below.
- **Crisp Borders + Hard 3D Lips (No Blurry Drop Shadows)**:
  - Canvas background: `CanvasCream #FBF8F3` (or `CameraDark #14110F` on the live Camera tab).
  - Passive content containers: `SurfaceElevated #FFFDF9`, `1.5dp/pt` crisp hairline `#E5DDD2`, `0dp` blur shadow.
  - Interactive cards, tiles, and buttons: `SurfaceElevated` or semantic fill + **`1.5–2.0dp/pt` crisp outline** + **`3–4dp/pt` solid darker bottom 3D lip** that depresses downward on press (`80ms` ease-out + platform haptic).
- **Concentric Corner Geometry**: `r_inner = max(0, r_outer - padding)` everywhere:
  - Modal dialog: `28` outer / `16` buttons
  - Hero / Review card: `24–28` outer / `12–16` inner photo & wells
  - Standard card / input: `16–20` outer / `12` inner items
  - Floating bottom nav capsule: `34` outer capsule (`68` height), `6` inset → `28` inner active capsule

---

## 2. Color & Typography Tokens

### Palette (All Text Pairs ≥ WCAG 2.2 AA)
| Token | Hex | Lip / Companion | Role |
| :--- | :---: | :---: | :--- |
| `CanvasCream` | `#FBF8F3` | — | Primary warm screen canvas |
| `SurfaceElevated` | `#FFFDF9` | `BorderCrisp #E5DDD2` / `LipNeutral #DDD2C5` | Crisp elevated cards, inputs, sheets, floating nav |
| `SurfaceTonal` | `#FFF4E8` | `BorderTonal #F2DFC8` | Tonal wells, progress tracks, soft chips |
| `SurfaceWarmActive` | `#FFE6CF` | `ActionOrangeInk #B34700` (`4.58:1`) | Active nav capsule, selected chips |
| `SurfaceMuted` | `#F4ECE2` | — | Disabled faces, quiet ghost hover |
| `StackPeekMid / Back` | `#F5EDE3 / #EDE3D6` | `#E5DDD2` | Neutral Discover deck layers |
| `InkPrimary / Secondary / Tertiary` | `#211B18 / #524A44 / #6E655E` | — | `16.74:1` / `8.54:1` / `5.61:1` on `#FFFDF9` |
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
| **`WordwayTextField`** | M3 `OutlinedTextField` / SwiftUI `.roundedBorder` | Clean external top label (`13sp SemiBold`), `52dp` warm-white box (`16dp` radius), `1.5dp` `#D9CFC4` rest border → `2.0dp` `#C24E00` focused border + subtle `#FFF4E8` tint, comfortable `14dp` horizontal padding, clear placeholder `#6E655E`. |
| **`WordwayToggle`** | M3 `Switch` / iOS stock `Toggle` | `54×32dp` rounded pill track (`#E5DDD2` off with `#D5C9BC` top inset rim, `#24783C` on with `#1B5E2F` rim), `24dp` crisp `#FFFDF9` circular thumb with `2dp` bottom lip sliding smoothly (`160ms` spring) + selection haptic. |
| **`WordwayCheckbox`** | M3 `Checkbox` | `26×26dp` tactile rounded square (`8dp` radius, `2dp` `#C9BEB2` border + `2dp` bottom lip unchecked; `#24783C` fill + `#1B5E2F` lip + white vector checkmark checked), wrapped in `48dp` row touch target. |
| **`WordwayProgressBar`** | M3 `LinearProgressIndicator` / iOS `ProgressView` | `12dp` chunky pill track (`#F0E6DA` with subtle `1dp` `#E5DDD2` border), animated fill bar (`#FF9D4D` or `#24783C`) with a **`3dp` translucent white glossy highlight stripe** along the upper edge (classic Duolingo candy bar). |
| **`WordwayDialog`** | M3 `AlertDialog` / iOS `.alert` | Full-screen `#14110F @ 52%` scrim + centered `#FFFDF9` modal (`28dp` radius, `2dp` `#E5DDD2` border, `5dp` `#DDD2C5` bottom lip, `22dp` padding), bold `Nunito` title, `Be Vietnam Pro` body, and tactile `WordwayPrimaryButton` + `WordwaySecondaryButton` / `WordwayGhostButton` footer. |
| **`WordwaySegmentedBar`** | iOS `.segmented` `Picker` | `48dp` `#F2E9DF` outer pill (`18dp` radius, `1.5dp` `#E5DDD2` border, `4dp` padding) holding crisp `#FFFDF9` active tab (`14dp` concentric radius, `2dp` `#DDD2C5` bottom lip) with `#C24E00` bold ink vs `#524A44` inactive ink. |
| **`WordwayPrimaryButton` / `Secondary` / `TonalChip` / `Ghost`** | M3 `Button` / `OutlinedButton` / `TextButton` | 4-tier hierarchy: `50dp + 4dp` 3D lip (`+3dp` press depression), `46dp + 3dp` secondary lip, `38dp+` bordered tonal pill chip, `44dp+` ghost touch target. |
| **`WordwayIcon`** | Unicode `♪ ★ ✓ ←` & mixed SF/Canvas icons | Single unified geometric vector icon vocabulary (`2.2dp` rounded stroke, `Round` cap & join) covering `Home`, `Library`, `Camera`, `Gamepad`, `Sparkle`, `Settings`, `Speaker`, `Mic`, `Photo`, `Star`, `Check`, `Back`, `Forward`, `Plus`, `Trash`, `Share`, `Flag`, `Refresh`, `Hint`, `Close`, `Scenarios`. |

---

## 4. Edge-to-Edge Window Hygiene
- **Android**: `MainActivity` invokes `enableEdgeToEdge()` with transparent status and navigation bars; system bar icon polarity adapts cleanly to `CanvasCream` (light bars) vs `CameraDark` (dark bars).
- **iOS**: Root `ZStack` fills full safe-area background (`CanvasCream` / `CameraDark`) and floats `WordwayPillBottomBar` over scrolling content with matching bottom content padding (`112pt`).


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
  - `WordwaySceneryBackdrop`: pastel corner blobs (`#FFF0C7`, `#DCECC4`, `#FFDFC2`), twinkling 4-point gold stars, and layered sunlit meadow hills (`#D5E69C`, `#A9CC64`, `#7DAE44`) with animated swaying sprouts on Home, Voice Ask, and Minigame screens.
  - `WordwayPulsingOrb` (concentric pulsing orange Speaker/Mic buttons), `WordwayTurtleSlowButton` (`0.75x` slow playback across Listen, Review & Ask), `WordwayOrangeCardBack` (winking tangerine tiles for Memory Flip), and `WordwayCelebrationBurst` (confetti sparkle burst on correct answers & card saves).

---

## 6. Camera 3-Tab Separation & Storybook Modal System

- **Camera (`AskScreen` / `AskTabView`) Fixed Header & Strict 3-Tab Separation**:
  - Top bar anchors the processing status pill (`• Ngoại tuyến` / `• Bản thử ngoại tuyến` / `• AI đám mây`), Track pill (`EN · A2`), and the **`Nói | Ảnh | Gõ`** pill switcher at one fixed top Y coordinate so switching never shifts or collides with the keyboard.
  - **`Ảnh`**: Full-bleed dark viewfinder (`CameraDark`) displaying either the real picked photo full-bleed with top/bottom gradient scrims or a warm illustrated Studio card with Bé Cam (`mascot_camera`) and focus brackets (never raw `.jpg` filenames). Bottom dock holds a 1-row frosted offline demo strip + `[Gallery] [80dp Double-Ring "Chụp" Shutter] [Scenarios]` — **zero chat/text input**.
  - **`Nói`**: Bright Storybook Cream stage (`WordwaySceneryBackdrop`) with Bé Cam (`mascot_mic`), 96dp pulsing `WordwayPulsingOrb` microphone CTA, tappable spoken prompt chips, and Scenarios trigger — **zero chat/text input**.
  - **`Gõ`**: Dedicated bright Storybook multi-turn chat log (the **only** tab displaying the chat composer) keeping session Q&A bubbles + inline `CardCandidate` save cards + `"Làm mới"` reset + optional photo attachment (hidden during photo-free `Scenario` sessions per `GLOSSARY.md`).
  - **Draggable 3-Snap Results Sheet (`Ảnh` & `Nói`)**: Starts collapsed (`HIDDEN`), springs to `HALF` (~58%) on Ask, expands to `EXPANDED` (~88%) on upward drag or toggle, and collapses back to `HIDDEN` via downward drag, chevron-down button, or tapping the dimmed backdrop (leaving a compact `"Xem lại câu trả lời"` reopen pill).
- **Two-Pattern Storybook Modals (Replacing Single Boxy Dialog)**:
  - **Pattern A — `WordwayBottomSheet` / `WordwayBottomSheetOverlay`**: Full-overlay draggable Storybook bottom sheet (covers bottom pill nav, pastel emblem header + circular `×` close button, IME-aware scroll body, sticky footer) for forms & pickers (*Tự tạo thẻ mới*, *Tạo chuyến đi mới*, *Hội thoại tình huống*, *Chọn ảnh thử nhanh*).
  - **Pattern B — `WordwayDialog` / `WordwayDialogOverlay`**: Spring-animated Storybook floating modal with pastel emblem header + `×` button, structured comparison/privacy highlight box, and balanced horizontal tactile buttons for short confirmations (*Từ trùng lặp*, *Bật AI đám mây?*, *Thêm ngôn ngữ mới?*).
  - **Brand Text Selection Tint**: Android `LocalTextSelectionColors` and iOS `.tint(WordwayColors.actionOrangePrimary)` replace default system blue selection handles/cursors globally.
