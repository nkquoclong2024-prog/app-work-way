# Mobile UI/UX Micro-Craft Research for Wordway

> **Status**: Design Research & Specification Baseline  
> **Scope**: Typography & Vietnamese Diacritic Craft · Tactile Buttons · Card Architecture & WCAG Color Restraint · Camera-First & Floating Navigation Polish · Consumer Microcopy  
> **Product Context**: Wordway — Vietnamese-first contextual language-learning app (Camera Ask, Photo-anchored Vocabulary Cards, FSRS-5 Review with 3-Band PAM pronunciation feedback, Minigames, and optional Moments/Discover widget-style card sharing) across Jetpack Compose (Android) and SwiftUI (iOS).  
> **Methodology**: Every guideline, metric, and pattern below is grounded in high-trust primary sources (W3C WCAG 2.2, Apple Human Interface Guidelines, Material Design 3 / M3 Expressive, Google Fonts Type Designer Guide & Specimens, Duolingo Design / Blog, Google Lens / Keyword Blog) and mathematically verified against the W3C relative-luminance contrast formula.

---

## Executive Summary & Root-Cause Diagnosis

Wordway already has a strong brand direction: warm cream surfaces, friendly rounded mascots, bright tangerine + botanical green energy, and a clear camera-first loop. However, auditing the current Android (`mobile/androidApp/src/main/kotlin/com/wordway/android/ui/`) and iOS (`mobile/iosApp/WordwayApp/`) implementations against primary mobile craft standards explains why the UI currently reads as an **early wireframe** rather than a polished consumer app:

1. **Broken Primary Button Contrast & Flat Hierarchy**: Current `WordwayColorScheme` maps `primary = #FF9D4D` with `onPrimary = #FFFDFA`, producing a **2.03:1** contrast ratio—failing both WCAG 2.2 AA Normal (`4.5:1`) and Large (`3.0:1`) thresholds. Secondary actions fall back to unstyled `TextButton`s or low-affordance text taps.
2. **Saturated Card Flooding**: Filling whole vocabulary cards with `#FF9D4D` orange and `#FFF2A6` yellow strips causes visual fatigue, collapses figure-ground hierarchy, and leaves primary CTAs and mastery states with nowhere to stand out.
3. **Generic System Fonts Without Vietnamese Vertical-Metric Guardrails**: Relying on uncalibrated platform defaults without Vietnamese-tuned diacritic metrics, generous line-heights, or tabular figures (`tnum`) causes stacked Vietnamese accents (`ế`, `ữ`, `ộ`, `ẳ`, `Ắ`) to feel cramped or misaligned and numeric counters/timers to jitter horizontally.
4. **Cramped Camera Card & Non-Concentric Floating Bar**: Rendering the camera viewfinder inside a bounded light-mode card instead of an edge-to-edge dark canvas breaks camera-first immersion; the floating bottom capsule (`27dp` outer radius, `6dp` inset, `16dp` inner pill) violates concentric geometry (`27 - 6 = 21dp`) and mixes filled and stroked icons.
5. **Leaked Internal PRD/Engineering Copy**: User-visible UI strings expose internal spec identifiers (`F-30`, `F-04`, `F-27`, `F-33/F-34`, `EC-11`, `EC-27`, `EC-36`, `F-84`–`F-91`, `ManualCard`, `ProcessingMode`) across both Android and iOS screens.

The sections below establish exact, verifiable specifications to close every one of these gaps while keeping Wordway's youthful energy intact.

---

## 1. Typography & Vietnamese Diacritic Craft

### 1.1 Why Generic System Fonts & Playful Latin-Only Display Fonts Fail Vietnamese

Vietnamese (`Chữ Quốc ngữ`) is one of the most vertically demanding Latin-based scripts because vowels routinely combine a **base-letter modifier** (circumflex `^`, breve `˘`, horn `̛`) with a **tone mark** (acute `́`, grave `̀`, hook above `̉`, tilde `̃`, dot below `̣`) on the same glyph—producing **double-stacked upper diacritics** such as `ế`, `ữ`, `ộ`, `ẳ`, `ẫ`, `Ắ` (`U+1EAE`).

Per the official [Google Fonts Guide — Vertical Metrics](https://googlefonts.github.io/gf-guide/metrics.html) and [Google Fonts Guide — Diacritic Marks](https://googlefonts.github.io/gf-guide/diacritics.html), Latin-only playful display fonts and poorly localized fonts fail Vietnamese in four predictable ways:

1. **Vertical Clipping from Tight Ascender Metrics**: Google Fonts explicitly requires that a font's `sTypoAscender` and `hheaAscender` align with the tallest **`Abreveacute` (`Ắ`, `U+1EAE`)** across all weights (typically the Black/Bold master), that `WinAscent`/`WinDescent` encompass the absolute `yMax`/`yMin` bounding box, that `USE_TYPO_METRICS` is enabled in `OS/2`, and that `LineGap` is `0` ([Google Fonts Guide — Vertical Metrics](https://googlefonts.github.io/gf-guide/metrics.html)). Fonts built only for Western European Latin set ascenders for `Å` or `É`, clipping the top of `Ắ`, `Ế`, `Ổ` inside tight pill chips, buttons, and single-line headers.
2. **Broken Mark Stacking & Missing `mkmk` Anchors**: Without carefully engineered OpenType `GPOS` **Mark-to-Base (`mark`)** and **Mark-to-Mark (`mkmk`)** anchors (and Vietnamese-specific `top_viet` anchors), combining marks collide, float awkwardly high, or collapse into muddy black blobs at 12–15sp ([Google Fonts Guide — Diacritic Marks](https://googlefonts.github.io/gf-guide/diacritics.html)).
3. **Inter-Line Collisions Under Tight Leading**: Display typography tuned for English often uses `1.05×–1.15×` line-height. On multi-line Vietnamese headlines or bilingual example sentences, stacked upper accents collide with descenders (`g`, `p`, `q`, `y`, and underdots like `ộ`, `ặ`) on the line above ([Google Fonts Knowledge](https://fonts.google.com/knowledge)).
4. **Synthetic System Fallback Jarring**: When a playful Latin-only display font lacks Vietnamese precomposed glyphs (Unicode Latin Extended Additional `U+1EA0–U+1EF9`), iOS/Android silently substitute the system font (SF Pro / Roboto) *mid-word* for accented letters—producing an unmistakably broken, amateur appearance (`Học t` in rounded display + `ừ` in skinny Roboto).

### 1.2 Open Font License (OFL 1.1) Google Fonts Comparison for Vietnamese

All five candidate families below are distributed under the **SIL Open Font License 1.1** (free for commercial mobile bundling on iOS and Android) with verified Vietnamese (`vietnamese` subset) coverage on Google Fonts:

| Typeface (Official Specimen) | Classification & Designers | Weights & Styles | Vietnamese Diacritic Craft | Youthful Warmth & Brand Fit | Tabular Figures (`tnum`) | Best Role in Wordway |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **[Be Vietnam Pro](https://fonts.google.com/specimen/Be+Vietnam+Pro)** | Neo-grotesque sans-serif (Lâm Bảo, beGroup, Google Fonts) | 9 weights (100–900) + true italics (18 styles) | **Best-in-class (Native)**. Architected from day one around Vietnamese diacritics; compact, balanced stacked accents stay crisp at 12–14sp without inflating line boxes. | Clean, modern, approachable; slightly calmer/crisper than rounded display faces. | Supported via OpenType figures (verify bundled TTF `tnum` table; pair with `fontFeatureSettings = "tnum"`). | **Primary UI & Body** (definitions, bilingual examples, settings, chips, labels). |
| **[Nunito](https://fonts.google.com/specimen/Nunito)** | Well-balanced rounded sans-serif (Vernon Adams, Jacques Le Bailly) | Variable (`200–1000`) + italics | **Very Good**. Full Vietnamese set with friendly rounded accents; slightly taller vertical footprint at heavy weights—needs ≥`1.25×` line-height on headings. | **Highest youthful/Duolingo warmth**. Rounded terminals echo Wordway's rounded wordmark and mochi/citrus mascots. | Supported in modern variable/static builds; confirm `tnum` in bundled file or use Be Vietnam Pro for numeric stats. | **Display, Headlines & Primary 3D Button Labels** (700/800/900). |
| **[Plus Jakarta Sans](https://fonts.google.com/specimen/Plus+Jakarta+Sans)** | Geometric-humanist sans-serif (Gumpita Rahayu / Tokotype) | Variable (`200–800`) + italics | **Excellent**. Built by Southeast Asian type foundry Tokotype with generous x-height, open counters, and clean Vietnamese stacking. | Contemporary consumer-tech warmth (friendly without feeling juvenile; scales smoothly from Gen Z to adult learners). | **Explicitly engineered** tabular figures (`.tf` / `tnum`) in upstream family. | **Best Single-Family Alternative** if Wordway wants one lean variable font bundle for both Display and Body. |
| **[Quicksand](https://fonts.google.com/specimen/Quicksand)** | Geometric rounded display sans (Andrew Paglinawan, Thomas Jockin) | Variable (`300–700`, no italics, no 800/900 Black) | **Good at large sizes, weaker at small UI sizes**. Wide circular geometry and max weight 700 reduce contrast and scannability in dense Vietnamese body copy. | Very playful/bubbly, but lacks ExtraBold/Black punch for tactile CTA hierarchy. | Limited utility for dense numeric dashboards. | **Optional Minigame / Celebration Display Only**; do **not** use for body text or primary UI. |
| **[Lexend](https://fonts.google.com/specimen/Lexend)** | Low-visual-stress reading sans (Dr. Bonnie Shaver-Troup, Thomas Jockin) | Variable (`100–900`, no italics) | **Very Good**. Generous horizontal spacing and unambiguous letterforms explicitly designed to reduce visual crowding and improve reading fluency. | Friendly-neutral / academic accessibility feel; less expressive than Nunito or Plus Jakarta Sans. | Good digit legibility; wider metrics consume more horizontal space on small phones. | **Optional "Easy-Read / Dyslexia-Friendly" Accessibility Mode** toggle in Settings, not the default brand voice. |

#### Recommended Font Strategy for Wordway

- **Primary Recommendation (Two-Voice Consumer Pairing — Duolingo Model)**:
  - **Display, Section Titles & Tactile CTA Buttons**: **Nunito** (`Bold 700`, `ExtraBold 800`). Gives Wordway the bouncy, welcoming friendliness of Duolingo's Feather / DIN Next Rounded pairing ([Duolingo Shape Language](https://blog.duolingo.com/shape-language-duolingos-art-style/)) with zero licensing fees and real Vietnamese diacritics.
  - **Body Copy, Bilingual Card Examples, Phonetic Glosses & UI Metadata**: **Be Vietnam Pro** (`Regular 400`, `Medium 500`, `SemiBold 600`, `Bold 700`). Guarantees zero diacritic muddiness or clipping in Vietnamese-first study content.
- **Lean Bundle Alternative (Single Variable Font)**: Bundle **Plus Jakarta Sans** variable font (`400–800`) across both iOS and Android (~120KB WOFF2/TTF subset) for modern, high-craft warmth with native tabular figures and strong Vietnamese craft.
- **Zero-Bundle Platform Fallback (iOS only)**: Apple's [HIG Typography](https://developer.apple.com/design/human-interface-guidelines/typography) provides **SF Pro Rounded** (`Font.system(..., design: .rounded)`) with full Vietnamese metrics and automatic Dynamic Type scaling, though bundling Nunito + Be Vietnam Pro (or Plus Jakarta Sans) ensures true cross-platform brand identity between Android Compose and iOS SwiftUI.

> **Important Vietnamese Rule**: **Avoid `ALL CAPS` on Vietnamese buttons and section headers.** Uppercase Vietnamese stacked accents (`Ắ`, `Ế`, `Ổ`, `Ữ`) sit significantly higher than lowercase accents and lose distinct word-shape contours, slowing scanning and increasing top clipping. Both [Material 3 Content Design](https://m3.material.io/foundations/content-design/writing/overview) and [Apple HIG Writing](https://developer.apple.com/design/human-interface-guidelines/writing) recommend **sentence case** for UI labels and buttons.

### 1.3 Wordway Mobile Type Scale (Grounded in M3 & Apple HIG)

Anchored to [Material 3 Type Scale Tokens](https://m3.material.io/styles/typography/type-scale-tokens) (5 semantic roles × baseline/emphasized variants in `sp`) and [Apple HIG Typography / Dynamic Type](https://developer.apple.com/design/human-interface-guidelines/typography) (17pt default body, 11pt absolute floor, Dynamic Type relative scaling), with **Vietnamese-safe line heights** (+2–4sp breathing room above Latin-only minimums so stacked diacritics never touch across lines):

| Wordway Role | M3 / iOS HIG Anchor | Font Family & Weight | Size (`sp` / `pt`) | Line Height (Ratio) | Letter Spacing | Numeric / Feature Rules | Primary Use Cases |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **`displayMetric`** | M3 Display Small / HIG Large Title (`34pt`) | Nunito `ExtraBold (800)` | `34` | `42` (`1.24×`) | `-0.4` | **`tnum` ON** | Hero retention `%`, streak count, minigame score |
| **`headlineLarge`** | M3 Headline Medium (`28sp`) / HIG Title 1 (`28pt`) | Nunito `ExtraBold (800)` | `26` | `34` (`1.31×`) | `-0.2` | Default | Screen greeting, Review flashcard headword |
| **`headlineSmall`** | M3 Headline Small (`24sp`) / HIG Title 2 (`22pt`) | Nunito `Bold (700)` | `22` | `30` (`1.36×`) | `-0.1` | Default | Modal/sheet titles, Discover hero term |
| **`titleLarge`** | M3 Title Large (`22sp`) / HIG Title 3 (`20pt`) | Nunito `Bold (700)` | `19` | `26` (`1.37×`) | `0` | Default | Section headers, Dashboard card title |
| **`titleMedium`** | M3 Title Medium (`16sp`) / HIG Headline (`17pt`) | Be Vietnam Pro `SemiBold (600)` | `16` | `24` (`1.50×`) | `0` | `tnum` on counts | Vocabulary card word, list row title, alert title |
| **`bodyLarge`** | M3 Body Large (`16sp`) / HIG Body (`17pt`) | Be Vietnam Pro `Regular (400)` | `16` | `25` (`1.56×`) | `0` | Default | Bilingual AI answer, Vietnamese example sentence |
| **`bodyMedium`** | M3 Body Medium (`14sp`) / HIG Subheadline (`15pt`) | Be Vietnam Pro `Regular (400)` | `14` | `22` (`1.57×`) | `0.1` | Default | Secondary descriptions, card gloss, notice banner |
| **`labelButton`** | M3 Label Large (`14sp` Emphasized) / HIG Headline | Nunito `ExtraBold (800)` | `15` | `20` (`1.33×`) | `+0.2` | Sentence case | Primary & secondary button labels (`Lưu thẻ`, `Ôn ngay`) |
| **`labelChip`** | M3 Label Medium (`12sp`) / HIG Caption 1 (`12pt`) | Be Vietnam Pro `SemiBold (600)` | `12` | `17` (`1.42×`) | `+0.2` | **`tnum` ON** | Topic tags, PAM phoneme chips, mastery pills |
| **`labelNav`** | M3 Label Small (`11sp`) / HIG Caption 2 (`11pt` floor) | Be Vietnam Pro `SemiBold (600)` | `11` | `14` (`1.27×`) | `+0.2` | `maxLines = 1` | Bottom navigation labels, timestamps (**never < 11pt**) |
| **`phoneticIPA`** | Specialized linguistic role | Be Vietnam Pro `Medium (500)` or system sans (full IPA glyphs) | `14` | `20` (`1.43×`) | `+0.3` | Verify `/θ ð ŋ ʃ ʒ ə ɪ ʊ/` coverage | IPA transcription under headword (fallback to Noto Sans / SF Pro if IPA glyph missing) |

#### Tabular Figures (`tnum`) Specification
Per [Material 3 Typography](https://m3.material.io/styles/typography/applying-type) and [Apple HIG Typography](https://developer.apple.com/design/human-interface-guidelines/typography), apply **tabular (monospaced) figures** to every live-updating or vertically aligned numeral—FSRS due counters (`12 thẻ`), 7-day retention (`86%`), streak counts (`14 ngày`), minigame countdown timers (`00:45`), and download progress (`48 MB / 120 MB`):
- **Jetpack Compose (Android)**: `TextStyle(fontFeatureSettings = "tnum")`
- **SwiftUI (iOS)**: `.monospacedDigit()`
- **Accessibility Scaling**: Never hardcode `dp` for text sizes on Android (always use `sp`), and always attach `relativeTo:` on SwiftUI `.font(.custom(..., size:, relativeTo:))` so iOS Dynamic Type scales cleanly ([Apple HIG Typography](https://developer.apple.com/design/human-interface-guidelines/typography)).

---

## 2. Buttons & Tactile Micro-Interactions

### 2.1 Why Tactile Buttons Elevate Youthful Consumer Apps

Wireframe buttons fail for two reasons: **low contrast / timid sizing** (flat boxes or raw `TextButton` links with no clear hit boundary) and **zero physicality** (a static rectangle that flashes grey on tap).

Primary sources converge on bolder, more tactile buttons:
- **Duolingo's Tactile 3D Language** ([Duolingo Design](https://design.duolingo.com/), [Duolingo Shape Language](https://blog.duolingo.com/shape-language-duolingos-art-style/), [Duolingo Core Tabs Refresh](https://blog.duolingo.com/redesigning-duolingo-core-tabs/)): Interactive buttons use a chunky **4dp solid darker bottom lip** ("3D base") paired with generous rounded corners (`12–16dp` or pill). On press, the top face translates downward (`+3..4dp`) to collapse the lip, delivering unmistakable arcade-key physicality that turns repetitive study actions into satisfying micro-wins.
- **Material 3 Expressive Research** ([Material 3 Expressive Overview](https://m3.material.io/), [M3 Button Specs](https://m3.material.io/components/buttons/specs), [Google Design](https://design.google/)): Google's UX and eye-tracking research behind M3 Expressive found that bolder, clearly differentiated expressive controls let users spot primary actions **up to 4× faster** than muted standard layouts. M3 Expressive defines five heights—Extra Small (`32dp`), Small (`40dp`), Medium (`48dp`), Large (`56dp`), and Extra Large (`64dp`)—and pairs shape-morphing press states with spring physics.
- **Touch Target Floors (Platform + Accessibility)**:
  - **Android / Material 3**: Minimum **`48×48dp`** interactive touch target ([M3 Accessibility & Button Specs](https://m3.material.io/components/buttons/specs)).
  - **iOS / Apple HIG**: Minimum **`44×44pt`** hit region ([Apple HIG — Buttons](https://developer.apple.com/design/human-interface-guidelines/buttons)).
  - **WCAG 2.2 SC 2.5.8 (Level AA)**: Web/pointer floor of `24×24 CSS px` ([W3C WCAG 2.2](https://www.w3.org/TR/WCAG22/#target-size-minimum))—mobile apps must target the stricter **44pt / 48dp** ergonomic standard, especially for one-handed thumb use.

### 2.2 Wordway 4-Tier Button Hierarchy & Anatomy Specification

Never place two Primary 3D buttons side-by-side at equal weight; each screen viewport should have **one unmistakable Primary CTA**. Replace unstyled text links (`TextButton("Hủy")`, inline text in `WordwayNoticeBanner`) with Tonal or Ghost buttons that enforce `44pt/48dp` hit targets and clear visual boundaries.

```text
┌─────────────────────────────────────────────────────┐  ─┐
│               [icon 20dp]  Ôn ngay (12)             │   │  Top Face: 50–52dp height
│                                                     │   │  Radius: 16dp (continuous)
└─────────────────────────────────────────────────────┘  ─┤
 █████████████████████████████████████████████████████   ─┴─ Bottom 3D Lip: 4dp solid darker shade
  Rest state: offsetY = 0dp, lip = 4dp                      Total visual height = 54–56dp
  Pressed state: offsetY = +3dp, lip = 1dp (80ms spring)    Min touch target: 48dp / 44pt
```

| Tier | Component Role | Height & Min Target | Corner Radius | Surface Fill & Border | 3D Bottom Lip | Text / Icon Color & Verified WCAG Ratio | Press State & Haptics |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **1A. Primary CTA — Vibrant Tangerine** *(Playful default on light cards)* | Main learning/play CTA (`Ôn ngay`, `Chơi ngay`, `Tiếp tục`) | Visual `52dp` (+ `4dp` lip = `56dp`) · Target ≥ `48dp`/`44pt` | `16dp` (continuous) | `#FF9D4D` fill · `1dp` `#E58335` top/side hairline | `4dp` `#D6711C` (`3.31:1` vs `#FFFDF9`, passes SC 1.4.11) | **`#211B18`** (Nunito ExtraBold 15sp) → **`8.25:1` (WCAG AAA)** | Depress `translateY(+3dp)`, lip → `1dp` (`80ms`), iOS `UIImpactFeedbackGenerator(.medium)` / Android `KEYBOARD_TAP` |
| **1B. Primary CTA — Burnt Orange** *(White-text CTA & dark camera overlays)* | High-impact white-label CTA (`Chụp để hỏi`, `Lưu thẻ`, `Gửi Moment`) | Visual `52dp` (+ `4dp` lip = `56dp`) · Target ≥ `48dp`/`44pt` | `16dp` or Full Pill (`999dp`) | `#C24E00` fill · no outer border needed | `4dp` `#9A3B00` (`6.89:1` vs `#FFFDF9`) | **`#FFFFFF`** (Nunito ExtraBold 15sp) → **`4.79:1` (WCAG AA Normal)** | Depress `translateY(+3dp)`, lip → `1dp`, iOS `.medium` impact / Android `CONFIRM` |
| **1C. Primary CTA — Forest Success** | Mastery & save completion (`Đã nhớ`, `Lưu vào bộ thẻ`) | Visual `52dp` (+ `4dp` lip = `56dp`) | `16dp` | `#24783C` fill | `4dp` `#1B5E2F` (`7.69:1` vs `#FFFDF9`) | **`#FFFFFF`** → **`5.49:1` (WCAG AA Normal)** | Depress + iOS `UINotificationFeedbackGenerator(.success)` / Android `CONFIRM` |
| **2. Secondary Tactile Button** | Equal-rank secondary action (`Tự tạo thẻ`, `Nghe mẫu`, `Bỏ qua`) | Visual `48dp` (+ `3dp` lip = `51dp`) · Target ≥ `48dp`/`44pt` | `16dp` | `#FFFDF9` fill · `1.5dp` `#8D8074` border (`3.78:1`, passes SC 1.4.11) | `3dp` `#D9CFC4` (subtle warm depth) | **`#211B18`** → **`16.74:1` (WCAG AAA)** | Depress `translateY(+2dp)`, fill tints to `#FFF4E8`, iOS `.light` impact |
| **3. Tonal Soft Pill / Chip Button** | Filter pills, quick prompts, inline card actions (`Đọc chậm`, `Đổi chủ đề`) | Visual `36–40dp` · Touch target padded to **`48dp`/`44pt`** | Full Pill (`999dp`) or `12dp` | `#FFF4E8` fill · `1dp` `#F2DFC8` border (no 3D lip) | None (stays visually subordinate to Primary CTA) | **`#B34700`** → **`5.07:1` (WCAG AA Normal)** | Scale `0.97` + fill `#FFE6CF`, iOS `UISelectionFeedbackGenerator` |
| **4A. Ghost / Quiet Action** | Dialog cancel (`Hủy`), banner action (`Thử lại`), top-bar icon action | Visual `40dp` · Touch target **`48×48dp` / `44×44pt`** | `12dp` | Transparent at rest → `#F4ECE2` on press | None | **`#524A44`** (`8.54:1`) or **`#C24E00`** (`4.72:1` on `#FFFDF9`) | Immediate background highlight + subtle `0.98` scale (never static unstyled text!) |
| **4B. Destructive CTA** | Confirm delete modal (`Xóa thẻ`, `Xóa hồ sơ`) / in-settings row | `48–52dp` | `16dp` | Confirm modal: `#C43327` + `4dp` `#9B241A` lip · Settings row: `#FDECEC` tonal fill | `4dp` on modal confirm only | Modal `#FFFFFF` on `#C43327` → **`5.45:1` (AA)** · Row `#B42318` on `#FDECEC` → **`5.76:1` (AA)** | iOS `UINotificationFeedbackGenerator(.warning)` / Android `REJECT` |

### 2.3 Causal Haptic Feedback Policy
Per [Apple HIG — Playing Haptics](https://developer.apple.com/design/human-interface-guidelines/playing-haptics), haptics must build a **clear cause-and-effect relationship** and never fire gratuitously on passive scrolls:
- **Camera shutter capture**: Crisp `medium` impact paired with brief viewfinder flash fade (`120ms`).
- **3D button press**: Subtle `light`/`medium` impact on touchdown or release.
- **Minigame tile match / PAM "Rõ" pass**: System `success` haptic + bouncy scale spring (`1.0 → 1.04 → 1.0`).
- **Minigame mismatch / PAM "Thử lại"**: Gentle `error`/`warning` haptic + `±6dp` horizontal damped shake (`240ms`).
- **Tab switch / FSRS rating selection**: Crisp `selection` tick (`UISelectionFeedbackGenerator` / Android `CLOCK_TICK`).

---

## 3. Card Architecture, Surface Hierarchy & Color Restraint (60-30-10)

### 3.1 Mathematically Verified WCAG 2.1 / 2.2 Contrast Audit

All contrast ratios below were computed strictly from the [W3C WCAG 2.2 Relative Luminance & Contrast Ratio specification](https://www.w3.org/TR/WCAG22/#contrast-minimum) (`L = 0.2126·R + 0.7152·G + 0.0722·B`, `CR = (L₁ + 0.05) / (L₂ + 0.05)`):
- **SC 1.4.3 Contrast (Minimum) — Level AA**: `≥ 4.5:1` for normal text (`< 18pt` regular or `< 14pt` bold); `≥ 3.0:1` for large text (`≥ 18pt` / ~24px regular, or `≥ 14pt` / ~18.66px bold).
- **SC 1.4.11 Non-text Contrast — Level AA**: `≥ 3.0:1` for UI control boundaries (input outlines, checkboxes, active button edges) and meaningful graphical objects against adjacent colors ([W3C WCAG 2.2 SC 1.4.11](https://www.w3.org/TR/WCAG22/#non-text-contrast)).

#### A. Current Palette Audit (Why Current Surfaces & Buttons Fail)

| Foreground / Background Pair | Usage in Current Wordway | Exact Ratio | WCAG AA Normal (`4.5:1`) | WCAG AA Large / UI (`3.0:1`) | Verdict & Root Issue |
| :--- | :--- | :---: | :---: | :---: | :--- |
| `#FFFDFA` on `#FF9D4D` | `onPrimary` on `BrandOrange` (all Compose primary `Button`s!) | **2.03:1** | **FAIL** | **FAIL** | **Critical Bug**: Unreadable white text on bright orange buttons. |
| `#FFFFFF` on `#FF9D4D` | Pure white on `BrandOrange` | **2.06:1** | **FAIL** | **FAIL** | Never place white text/icons directly on `#FF9D4D`. |
| `#FFFFFF` on `#E56B1F` | White on mid-orange candidate (`#E56B1F`) | **3.25:1** | **FAIL** | PASS (Large only) | Too bright for 14–16sp white button labels; fails AA Normal. |
| `#FFFFFF` on `#E96D0B` | White on current `BrandOrangeVivid` | **3.15:1** | **FAIL** | PASS (Large only) | Fails AA Normal for body/button text. |
| `#FFFFFF` on `#CF5D00` | White on current `BrandOrangeDeep` | **4.02:1** | **FAIL** | PASS (Large only) | Close, but still short of `4.5:1` normal text floor. |
| `#FFFFFF` on `#399854` | White on current `ForestGreen` | **3.62:1** | **FAIL** | PASS (Large only) | Fails AA Normal on green CTA buttons & badges. |
| `#399854` on `#E7EBE1` | Current `ForestGreen` action text inside `WordwayNoticeBanner` | **2.998:1** | **FAIL** | **FAIL** | Fails even `3.0:1` by rounding margin; looks washed out. |
| `#FFFFFF` on `#D9483B` | White on current `DangerRed` | **4.25:1** | **FAIL** | PASS (Large only) | Short of `4.5:1`; darken slightly to `#C43327`. |
| `#FFFFFF` on `#A1CB35` | White on `BrandGreen` | **1.89:1** | **FAIL** | **FAIL** | Decorative/dark-ink only (`#211B18` on `#A1CB35` = `9.00:1`). |
| `#211B18` on `#FF9D4D` | Dark ink on full-orange vocabulary cards | **8.25:1** | PASS (AAA) | PASS | **Passes luminance, but fails UX hierarchy** (explained below). |
| `#211B18` on `#FFFFFF` | Primary dark warm ink on pure white | **17.01:1** | PASS (AAA) | PASS | Crisp, effortless reading contrast. |
| `#211B18` on `#FFFDF9` | Primary dark warm ink on elevated warm white card | **16.74:1** | PASS (AAA) | PASS | Ideal elevated card surface for Vietnamese study reading. |
| `#E9E1D8` on `#FFFDFA` | Current `BorderMuted` outline on white card | **1.27:1** | N/A | **FAIL (if sole control boundary)** | Acceptable for decorative card hairlines with shadow, **not** for input boxes or outlined buttons. |

#### B. Upgraded Accessible Wordway Color System (All Pairs Verified ≥ AA)

| Semantic Token | Hex | Paired Against | Exact Ratio | WCAG Status | Strict Role |
| :--- | :--- | :--- | :---: | :---: | :--- |
| `CanvasCream` | `#FBF8F3` | `InkPrimary #211B18` | **16.06:1** | AAA | 60% page background canvas |
| `SurfaceElevated` | `#FFFDF9` | `InkPrimary #211B18` | **16.74:1** | AAA | Elevated content cards, bottom sheets, floating nav |
| `SurfaceTonal` | `#FFF4E8` | `InkPrimary #211B18` | **15.68:1** | AAA | Nested progress wells, tonal chips, subtle callout containers |
| `InkPrimary` | `#211B18` | `SurfaceElevated #FFFDF9` | **16.74:1** | AAA | Headlines, headwords, body copy |
| `InkSecondary` | `#524A44` | `SurfaceElevated #FFFDF9` | **8.54:1** | AAA | Translations, IPA, subtitles |
| `InkTertiary` | `#6E655E` | `SurfaceElevated #FFFDF9` | **5.61:1** | AA Normal | Timestamps, inactive nav icons, helper hints |
| `BorderSubtle` | `#EBE2D8` | Card edge + soft shadow | `1.26:1` | Decorative only | Subtle 1dp card hairline (paired with drop shadow/elevation) |
| `BorderInteractive` | `#8D8074` | `SurfaceElevated #FFFDF9` | **3.78:1** | **SC 1.4.11 PASS** | Text fields, checkboxes, outlined buttons, focus rings |
| `BrandTangerine` | `#FF9D4D` | `InkPrimary #211B18` | **8.25:1** | AAA | Vibrant 3D CTA face (with dark ink), progress fills, mascots, wordmark |
| `ActionOrangePrimary` | `#C24E00` | `#FFFFFF` (and `#FFFDF9`) | **4.79:1** / **4.72:1** | **AA Normal PASS** | White-text primary CTAs, active text links, camera shutter accent |
| `ActionOrangeInk` | `#B34700` | `#FFF4E8` / `#FFE6CF` | **5.07:1** / **4.58:1** | **AA Normal PASS** | Tonal chip text, active bottom-bar pill icon & label |
| `ActionGreenPrimary` | `#24783C` | `#FFFFFF` / `#E7F5EC` | **5.49:1** / **4.88:1** | **AA Normal PASS** | Save/Mastery CTA, success notice banner action |
| `DangerPrimary` | `#C43327` | `#FFFFFF` | **5.45:1** | **AA Normal PASS** | Destructive confirm button |
| `DangerInk` | `#B42318` | `#FDECEC` | **5.76:1** | **AA Normal PASS** | Error banner & destructive settings row text |
| `PAMClear` (Band 1) | `#1E6B35` on `#E7F5EC` | Phoneme chip "Rõ" | **5.82:1** | **AA Normal PASS** | Pronunciation Clear band (pair with checkmark icon) |
| `PAMClose` (Band 2) | `#8C4A00` on `#FFF3DB` | Phoneme chip "Gần đúng" | **6.17:1** | **AA Normal PASS** | Pronunciation Close band (pair with tilde/dot icon) |
| `PAMRetry` (Band 3) | `#B42318` on `#FDECEC` | Phoneme chip "Thử lại" | **5.76:1** | **AA Normal PASS** | Pronunciation Needs-Retry band (pair with retry icon) |
| `CameraDark` | `#14110F` | `#FFFFFF` | **18.80:1** | AAA | Full-bleed camera viewfinder canvas & gradient scrims |

### 3.2 Why Saturated Orange Cards + Yellow Strips Look Amateur (Even When Dark Text Passes 8.25:1)

Even though `#211B18` on `#FF9D4D` satisfies WCAG luminance (`8.25:1`), flooding entire vocabulary cards with 100%-saturation tangerine (`#FF9D4D`) plus bright lemon strips (`#FFF2A6`) produces a wireframe/posterized feel for three documented UX reasons:

1. **Collapse of Figure-Ground Hierarchy**: Both [Material 3 Color Roles](https://m3.material.io/styles/color/roles) and [Apple HIG — Color](https://developer.apple.com/design/human-interface-guidelines/color) explicitly separate **neutral container surfaces** (`surface`, `surfaceContainerLowest..Highest`) from **accent/primary roles**. When a full card background wears the brand primary hue, primary buttons, progress bars, mastery badges, and phonetic highlights lose visual priority—everything shouts at equal volume.
2. **Chromatic Fatigue in Multi-Line Study Reading**: Consumer learning & wellness leaders celebrated for youthful warmth—**Duolingo** ([Core Tabs Refresh](https://blog.duolingo.com/redesigning-duolingo-core-tabs/)), **Headspace** ([Apple Design Awards](https://developer.apple.com/design/awards/)), **Drops** ([Google Play Best App](https://languagedrops.com/)), **Locket**, and **Speak**—all anchor study cards on **clean white or warm off-white surfaces (`#FFFFFF` / `#FFFDF9`)** with generous whitespace, confining high-chroma brand hues to illustrations, category icons, progress fills, and primary buttons.
3. **Photo Clashing**: Wordway is **photo-anchored**—user photos already contain rich, unpredictable colors (café wood, street food, blue sky, neon signs). Surrounding real user photography with saturated orange frames and yellow ribbons creates severe color vibration; neutral warm-white cards act like a gallery mat that makes every user photo look sharper.

#### The 60-30-10 Restraint Rule for Wordway
- **60% Calm Warm Neutral**: `#FBF8F3` screen canvas + `#FFFDF9` elevated cards (zero chromatic noise behind text and user photos).
- **30% Structural Depth & Tonal Framing**: `#211B18` / `#524A44` typographic hierarchy, `#FFF4E8` soft inner wells, `#EBE2D8` `1dp` hairlines, warm ambient shadows (`rgba(33, 27, 24, 0.06)`, `y = 4dp`, `blur = 12dp`), and full-bleed photos.
- **10% High-Energy Brand & Semantic Accents**: `#FF9D4D` / `#C24E00` tangerine + `#24783C` / `#A1CB35` green strictly on **primary 3D CTAs, active progress bars, streak badges, mascot art, and mastery states**.

### 3.3 Concentric Corner Geometry, Elevation & Spacing Rhythm

#### Concentric Corner Radius Formula
Per [Apple HIG — Layout](https://developer.apple.com/design/human-interface-guidelines/layout) (formalized in SwiftUI's `ConcentricRectangle` / `.concentric` shape) and [Material 3 Shape Scale Tokens](https://m3.material.io/styles/shape/shape-scale-tokens), nested rounded elements look crisp and intentional only when inner and outer corners share the same center point:

$$r_{\text{inner}} = \max(0,\; r_{\text{outer}} - \text{padding})$$

| Container Pattern | Outer Radius (`r_outer`) | Inner Padding | Concentric Inner Radius (`r_inner`) | Example in Wordway |
| :--- | :---: | :---: | :---: | :--- |
| Hero / Feature Card | `24dp` | `12dp` | **`12dp`** | Collection card photo frame or nested progress well |
| Compact Tile / Sheet Card | `20dp` | `8dp` | **`12dp`** | Minigame card or Ask result candidate inner chip |
| Floating Pill Bottom Bar | `32dp` (capsule) | `6dp` | **`26dp`** (capsule) | Active tab indicator inside floating nav bar *(currently mismatched at `27dp` outer / `16dp` inner!)* |
| Tactile Button + Icon Badge | `16dp` | `4dp` | **`12dp`** | Leading icon chip inside secondary action button |
| Full-Bleed Discover Deck | `28dp` | `12dp` | **`16dp`** | Overlay glass pills at top/bottom corners of Moment photo |

#### Spacing Rhythm (`4 / 8 / 12 / 16 / 20 / 24 dp`)
Adopt a strict 4dp base grid across Compose and SwiftUI—never use arbitrary values like `6dp`, `10dp`, `14dp`, `18dp` inconsistently across sibling tabs (the exact fragmentation Duolingo eliminated in [Elevating Craft: How We Refreshed Our Core Tabs](https://blog.duolingo.com/redesigning-duolingo-core-tabs/)):
- **`4dp`**: Tight text stack (headword → IPA, icon → micro badge).
- **`8dp`**: Inline chip gaps, icon-to-label spacing inside buttons.
- **`12dp`**: Vertical rhythm between stacked cards in a list; inner photo-to-copy padding.
- **`16dp`**: Standard screen horizontal margin (`16dp` left/right) and standard card internal padding (`16dp`).
- **`20dp`**: Hero card internal padding (`20dp`) and breathing space between card sections.
- **`24dp`**: Major section breaks on Home/Play hubs and bottom-sheet top padding.

#### Card Surface Depth Formula (Avoiding Heavy Outlines or Muddy Shadows)
Following [Material 3 Cards Guidelines](https://m3.material.io/components/cards/guidelines) (elevated, filled, and outlined containment):
- **Standard Content Card**: `#FFFDF9` fill + `1dp` `#EBE2D8` warm hairline + soft warm shadow (`color = #211B18 @ 6%`, `y = 4dp`, `blur = 12dp`).
- **Interactive Tactile Card / Game Tile**: `#FFFDF9` fill + `1.5dp` `#E2D8CC` border + `3dp` solid bottom lip `#DFD4C8` (gives interactive affordance distinct from non-clickable informational cards).
- **Photo Overlay Scrim**: Whenever white text or pills sit over user photography, apply a vertical bottom scrim (`#14110F` `0%` at `y = 45%` → `72%` at `y = 100%`) so text contrast remains `≥ 7:1` even on bright white sunlit photos.

### 3.4 Five Signature Wordway Card Patterns

#### (a) Home Progress Dashboard Card *(7-Day Retention & Weakest Topic)*
- **Surface**: Elevated `#FFFDF9` card (`24dp` radius, `20dp` padding, `1dp` `#EBE2D8` border, soft shadow)—replaces heavy orange/yellow banding.
- **Layout**:
  - Top row: Left column displays `titleLarge` headline (`Nhớ sau 7 ngày`), bold `displayMetric` (`86%`, `tnum` ON, `#211B18`), and a concise `bodyMedium` subtitle (`+12% so với tuần trước`, `#24783C`); right slot anchors `WordwayMascotBadge` (`64dp`) cleanly inside a soft `#FFF4E8` circle without pushing text to wrap awkwardly.
  - Middle bar: Full-pill (`999dp`) `10dp`-tall progress bar with `#FFF4E8` track and `#FF9D4D` fill + subtle `#FFB97B` top inner highlight.
  - Weakest-topic callout well: Concentric `12dp` inner strip (`#FFF4E8` fill, `12dp` padding) showing a single tappable focus pill (`Ôn lại chủ đề: Quán cà phê · 4 thẻ`, `#B34700` icon/label, `5.07:1`).
  - Bottom CTA: One full-width **Tier 1A/1B Primary 3D Button** (`Ôn ngay · 12 thẻ`).

#### (b) Vocabulary Collection Card *(Photo-Anchored Word Card)*
- **Surface**: Elevated `#FFFDF9` card (`20dp` radius, `12dp` padding, `1dp` `#EBE2D8` border)—**zero solid `#FF9D4D` body fill and zero `#FFF2A6` highlight strips**.
- **Photo Hero**: Top `16:10` (or `128dp` height in 2-column grid / `96×96dp` leading square thumbnail in compact list) photo with concentric `12dp` radius (`20 - 8 = 12` or `20 - 12 = 8`). Subtle bottom-left mastery badge (`Đã thuộc` `#E7F5EC`/`#1E6B35`, `Đang học` `#FFF4E8`/`#B34700`, `Mới` `#F4ECE2`/`#524A44`) with frosted pill backing if placed over image.
- **Typography Stack**: `titleMedium` English headword (`Espresso`) + trailing `44pt`/`48dp` circular tonal audio button (`#FFF4E8` fill, `#B34700` speaker icon) on the same baseline; `phoneticIPA` (`/eˈspres.əʊ/`, `#6E655E`); `bodyMedium` crisp Vietnamese meaning (`Cà phê pha máy đậm đặc`, `#524A44`, max 2 lines).
- **Metadata Footer**: Subtle divider (`0.5dp` `#EBE2D8`) + topic tag pill & next-review relative time (`Ôn sau 3 ngày`, `tnum` ON, `#6E655E`).

#### (c) Active Review Card *(FSRS-5 + 3-Band PAM Phoneme Chips)*
- **Surface**: Single centered focal card on `#FBF8F3` canvas (`28dp` radius, `20dp` padding, `#FFFDF9`, subtle `4dp` bottom card lip `#E6DDD2` to evoke a physical flashcard deck).
- **Front / Back Progression**:
  - Photo occupies top `42%` of card (`16dp` concentric radius) with subtle tap-to-zoom affordance.
  - Headword in `headlineLarge` (`26sp` Nunito ExtraBold) + `phoneticIPA` + prominent `48dp` circular slow/normal TTS audio pills.
  - Back reveal animates cleanly (3D Y-axis flip or smooth vertical expand, `260ms` spring) revealing Vietnamese gloss + contextual example sentence in `bodyLarge` (`16sp / 25sp` line-height for effortless Vietnamese reading).
- **Strictly 3-Band PAM Pronunciation Feedback Strip**: Never render 5 colors or raw backend confidence percentages ([Apple HIG — Writing](https://developer.apple.com/design/human-interface-guidelines/writing)). Display color + icon + concise label chips (satisfying WCAG 1.4.1 Use of Color):
  - **Band 1 — Rõ (Clear)**: `#E7F5EC` fill · `#1E6B35` text & checkmark icon (`5.82:1`).
  - **Band 2 — Gần đúng (Close)**: `#FFF3DB` fill · `#8C4A00` text & dot/wave icon (`6.17:1`).
  - **Band 3 — Thử lại (Retry)**: `#FDECEC` fill · `#B42318` text & replay icon (`5.76:1`).
  - Individual phoneme chips (`40–44dp` touch height, `10dp` radius, `6dp` spacing) let learners tap any red/amber phoneme to replay isolated audio.
- **Thumb-Zone FSRS Rating Bar**: Anchored above safe area as 4 equal-width tactile buttons (`Quên`, `Khó`, `Ổn`, `Dễ`) with subtle interval hints underneath (`1 phút`, `12 giờ`, `3 ngày`, `7 ngày` in `11sp` `tnum`), color-coded solely on their 3dp bottom lips (`#C43327`, `#C24E00`, `#24783C`, `#1C6EA4`) over crisp `#FFFDF9` faces so the bottom row stays clean and scannable.

#### (d) Minigame Tile & Arena Cards *(Duolingo / Drops Tactile Pattern)*
- **Hub Cards**: `#FFFDF9` elevated cards (`20dp` radius, `16dp` padding) with a distinct `56×56dp` tinted icon medallion (`#FFF4E8` for Ghép thẻ, `#E7F5EC` for Nghe chọn, `#EEF4FF` for Nói từ) + `titleMedium` game name + 1-line benefit + best score badge (`tnum`). Avoid filling entire hub cards in orange/yellow.
- **Play Arena Tiles** (e.g., *Ghép thẻ* pairs):
  - **Idle**: `#FFFDF9` fill, `16dp` radius, `1.5dp` `#E2D8CC` border, `4dp` `#DDD2C5` bottom lip, min height `64dp`.
  - **Selected**: `#FFF4E8` fill, `2dp` `#C24E00` border, `4dp` `#C24E00` bottom lip, depressed `1dp`.
  - **Matched**: Brief `#E7F5EC` flash + `4dp` `#24783C` lip + `success` haptic, then gracefully fades to `35%` opacity (`#E7F5EC`) without collapsing grid geometry.
  - **Wrong Pair**: `#FDECEC` fill + `#C43327` border + `±6dp` horizontal shake (`240ms`) + `warning` haptic, automatically resetting to idle after `450ms`.

#### (e) Stacked Discover Moment Card *(Locket / Card-Deck Pattern)*
- **Photo-First Full-Bleed Frame**: Aspect ratio `4:5` (or `1:1` matching home-screen widget framing like Locket), `28dp` corner radius, edge-to-edge user photo with **no thick orange outer frame**.
- **Layered Depth Stack**: Show at most 2 background cards peeking underneath the top card using **neutral frosted warm cards** (`#F5EDE3` at `scale 0.95, offsetY +12dp`, and `#EDE3D6` at `scale 0.90, offsetY +22dp`) rather than flat orange rectangles (`#FFB579`, `#FFD3AF`) that compete with photography.
- **Overlays**:
  - Top-left frosted dark chip (`#14110F @ 55%` + blur, `16dp` concentric radius): author avatar/initial + handle + topic pill (`#FFFFFF` text).
  - Bottom dark gradient scrim (`0% → 72%` `#14110F` over lower `38%` of photo): `headlineSmall` English headword (`#FFFFFF`), `bodyMedium` Vietnamese gloss (`#FFFFFF @ 90%`), and inline compact audio play circle (`44dp` frosted glass).
- **Minimal Privacy-First Action Dock Below Card**: Strictly 2 tactile circular/pill actions aligned with Wordway's zero-vanity Discover rule (no likes/comments/counts): **Bỏ qua / Báo cáo** (compact quiet icon button, `48dp`) and **Lưu về bộ thẻ** (Primary 3D CTA pill `#C24E00` or `#24783C`, `52dp`).

---

## 4. Camera-First & Bottom Navigation Polish

### 4.1 Camera-First Viewfinder Architecture (Google Lens / Locket / iOS Camera HIG)

Primary sources emphasize removing chrome around live camera capture:
- [Apple HIG — Camera Control & Capture](https://developer.apple.com/design/human-interface-guidelines/camera-control): *"When capturing a photo or video, people appreciate a large preview image with as few visual distractions as possible. Avoid duplicating controls, like sliders and toggles."*
- [Google Lens Multisearch](https://blog.google/products/search/go-beyond-the-search-box-introducing-multisearch/) & [Visual Search Updates](https://blog.google/products/search/search-your-world-any-way-and-anywhere/): Uses an **edge-to-edge live dark AI viewfinder** paired with a **draggable bottom sheet** that slides up after capture, keeping the captured photo anchored at top while revealing structured results and a `"+ Add to your search"` / follow-up text prompt.

#### Concrete Wordway Camera-Ask Layout Spec
1. **Edge-to-Edge Dark Viewfinder (`#14110F`)**: Eliminate the light-cream boxed card around the camera preview. Let the live camera stream fill the viewport (from top status bar down to the shutter dock) with subtle `24dp` rounded preview corners on modern bezel-less devices (matching iOS Camera & Locket framing).
2. **Top Safe-Area Frosted Floating Chips**: Use translucent dark material (`#14110F @ 58%` + iOS `.ultraThinMaterial` / Android `RenderEffect` blur or dark translucent pill + `1dp` `#FFFFFF @ 16%` hairline, `44pt`/`48dp` hit height) per [Apple HIG — Materials](https://developer.apple.com/design/human-interface-guidelines/materials):
   - Left: Processing mode status pill (`Ngoại tuyến` / `AI Đám mây`, green/orange 8dp indicator dot — zero `F-30`/`F-34` codes).
   - Right: Flash toggle (`44dp` circle) *(legacy scenario drawer removed per `ADR-0013` to keep the viewfinder uncluttered)*.
3. **Subtle Reticle & Zero-Clutter Center**: Show at most 4 subtle translucent corner brackets (`24dp` arms, `2dp` stroke, `#FFFFFF @ 55%`) and a quiet single-line floating hint pill above the shutter (`Hướng camera vào vật muốn hỏi`) that auto-fades once the user taps shutter.
4. **Ergonomic Lower Thumb Dock (Dark Canvas)**:
   - Left (`48×48dp` rounded square `14dp` radius, `1.5dp` `#FFFFFF @ 60%` border): Recent photo gallery picker thumbnail.
   - Center (**`76dp` Concentric Double-Ring Shutter Button**): Outer `76dp` ring (`3.5dp` `#FFFFFF` stroke; warms to `#FF9D4D` when actively analyzing) + `4dp` transparent gap + inner `60dp` solid `#FFFFFF` circle that scales to `0.88` on press with crisp `medium` haptic.
   - Right (`48×48dp` frosted circle): Keyboard / Voice Ask toggle so users can ask text/voice questions without leaving the Camera tab.
5. **Post-Capture Results Bottom Sheet** ([M3 Bottom Sheets](https://m3.material.io/components/bottom-sheets/guidelines), [Apple HIG — Sheets](https://developer.apple.com/design/human-interface-guidelines/sheets)):
   - After snapping a photo, freeze the image in the top `35%` of the screen and slide up an elevated `#FFFDF9` modal sheet (`28dp` top corners, `36×4dp` `#D6C9BC` drag handle) holding: (1) compact photo-question follow-up bar (Lens Multisearch pattern), (2) bilingual streaming answer card, and (3) horizontal swipeable `CardCandidate` cards with one-tap `Lưu thẻ` 3D buttons.
   - Hide the bottom navigation bar whenever the camera capture view or results sheet is actively focused ([M3 Navigation Bar](https://m3.material.io/components/navigation-bar/guidelines)).

### 4.2 Floating Capsule Bottom Navigation Bar Polish

Grounded in [Apple HIG — Tab Bars](https://developer.apple.com/design/human-interface-guidelines/tab-bars) (navigation only, clear active indicator, never crowded) and [Material 3 Navigation Bar & Floating Toolbars](https://m3.material.io/components/navigation-bar/guidelines) ([M3 Toolbars](https://m3.material.io/components/toolbars/guidelines)):

#### Audit of Current `WordwayPillBottomBar` vs. Upgraded Spec

| Dimension | Current Implementation (`WordwayTheme.kt` / `.swift`) | Upgraded Micro-Craft Spec | Why It Fixes the Amateur Feel |
| :--- | :--- | :--- | :--- |
| **Backdrop & Float** | Wrapped in opaque `#FBF8F3` rectangle (`padding(horizontal=16, vertical=10)`); blocks scroll bleed. | **True floating capsule** overlaying edge-to-edge scrolling content (with `96dp` bottom content padding on lists + soft bottom fade scrim). | Eliminates the rigid "boxed footer bar" wireframe look; matches modern iOS / M3 Expressive floating chrome. |
| **Container Surface** | `#FEEEE3` peach slab (`27dp` radius, `shadowElevation = 2dp`). | `#FFFDF9 @ 96%` (with subtle blur on iOS `.regularMaterial` tinted warm white), `1dp` `#EBE2D8` border, soft shadow (`y = 6dp, blur = 18dp, #211B18 @ 9%`). | Crisp elevation contrast against `#FBF8F3` canvas; feels airy and refined instead of flat peach. |
| **Concentric Geometry** | Outer `27dp`, `6dp` vertical padding, inner active pill `16dp` (off by `5dp`!). | Outer **`34dp` (full capsule)** on `68dp` height, `6dp` inner padding → active pill **`28dp` (full capsule)** (`34 - 6 = 28dp`). | Exact concentric alignment immediately reads as precision craft. |
| **Active Pill & Contrast** | `#FFBA8B` orange rectangle + `#182233` navy on both active & inactive (almost no active/inactive color separation!). | Active pill `#FFE6CF` + **`#B34700`** icon & bold label (`4.58:1` AA); inactive transparent + **`#6E655E`** icon & medium label (`5.61:1` AA). | Clear figure-ground hierarchy; instant glanceable recognition of current tab. |
| **Icon Stroke Consistency** | Android `Canvas` mixes solid filled House/Star with thin `2.2dp` stroked Bookshelf/Camera/Gamepad; iOS mixes `house.fill` with outlined `books.vertical`. | Unified single icon system (**Lucide Rounded `2.0dp` stroke** on Android, **SF Symbols `.medium` / `.semibold`** on iOS): inactive = clean uniform `2.0dp` outline across all 4 tabs; active = consistent subtle filled/duotone variant. | Removes the "cobbled-together clipart" look caused by mixed icon styles. |
| **Center Camera Slot** | `82dp × 60dp` flat slot in same row, label hidden, identical stroke style as tabs. | Dedicated **`52×52dp` elevated circular/squircle camera button** (`#C24E00` fill + `#FFFFFF` camera glyph `4.79:1`, OR `#FF9D4D` + `#211B18` `8.25:1`) with `3dp` `#FFFDF9` halo ring and `3dp` bottom lip, protruding subtly (`-6dp`) above the capsule top edge (or centered pill CTA). | Visually honors Wordway's camera-first identity without breaking the 4 balanced navigation tabs (`Trang chủ`, `Thẻ`, `Chơi`, `Moments`). |
| **Badge Treatment** | Plain `8–9dp` green dot on `Thẻ` icon with no halo. | `10dp` `#24783C` dot (or compact numeric pill `12` in `tnum` when `dueReviewCount > 0`) ringed with a `1.5dp` `#FFFDF9` cutout stroke. | Cutout ring prevents badge bleed into underlying icon strokes. |
| **Typography Floor** | `10sp` / `10pt` labels (`WordwayPillBottomBar`). | **`11sp` / `11pt` `Be Vietnam Pro SemiBold`** (`maxLines = 1`). | Honors Apple HIG's strict `11pt` minimum legible size ([Apple HIG Typography](https://developer.apple.com/design/human-interface-guidelines/typography)) and prevents Vietnamese diacritic crush on `Trang chủ`, `Thẻ`, `Chơi`. |

---

## 5. Copy & Consumer-App Polish

Both [Apple HIG — Writing](https://developer.apple.com/design/human-interface-guidelines/writing) (*"In general, avoid technical or statistical jargon"*) and [Material 3 Content Design — Writing](https://m3.material.io/foundations/content-design/writing/overview) (*clear, concise, scannable, verb-first, zero internal system terminology*) treat UI copy as a primary pillar of visual craft. Even immaculate pixels immediately look like a developer prototype when PRD requirement IDs (`F-30`, `EC-27`) or Kotlin/Swift class names (`ManualCard`, `ProcessingMode`) appear on screen.

### 5.1 Wordway Copy Rules
1. **Zero Internal Identifiers**: Never render `F-xx`, `EC-xx`, `ADR-xx`, `PAM`, `FSRS`, `ManualCard`, `CardCandidate`, or `ProcessingMode` anywhere in user-facing UI strings (keep them solely in code comments/docs).
2. **Verb-First, 1–3 Word CTAs**: Every button says the exact outcome in natural Vietnamese (`Chụp để hỏi`, `Lưu thẻ`, `Ôn ngay`, `Tự tạo thẻ`, `Thử lại`). Avoid vague `"OK"`, `"Xác nhận"`, or wordy 6-word button labels.
3. **Friendly Peer Tone (Duolingo Principle)**: Encouraging, warm, non-academic Vietnamese—speak like a supportive study buddy rather than a system log.
4. **Scannable Hierarchy**: Max 1 line for titles/pills, max 2 lines for notice banners and helper copy; move detailed privacy/model explanations behind a clean `"Tìm hiểu thêm"` info sheet.

### 5.2 Exact Audit & Rewrite Table (Current Codebase Strings → Consumer Polish)

| File(s) Observed | Current User-Facing String (Wireframe / Engineering) | Polished Consumer Vietnamese Copy |
| :--- | :--- | :--- |
| `AskScreen.kt` | `"Đang dùng Bản demo ngoại tuyến (F-30) — thử hỏi ngay hoặc tải gói Offline trong Cài đặt."` | `"Đang ở chế độ thử ngoại tuyến. Hỏi ngay hoặc tải gói học trong Cài đặt."` |
| `AskScreen.kt`, `WordwayTabsView.swift` | `"Hàng đợi Cloud: 2 lượt chờ gửi lại (F-39)"` | `"2 câu hỏi sẽ tự gửi khi có mạng"` |
| `AskScreen.kt` | `"Đã đặt lại ngữ cảnh ảnh (F-13)."` | `"Đã làm mới ảnh"` |
| `AskScreen.kt`, `WordwayTabsView.swift` | `"Hỏi về ảnh hoặc vật thể (F-04)"` / `"Nhập câu hỏi của bạn (F-04)..."` | `"Hỏi về vật trong ảnh..."` / `"Bạn muốn hỏi từ nào?"` |
| `AskScreen.kt`, `WordwayTabsView.swift` | `"Mẫu thử nhanh ngoại tuyến (Demo F-30)"` | `"Thử nhanh không cần mạng"` |
| `AskScreen.kt` | `"Trùng từ 'coffee' (EC-11)"` | `"Từ 'coffee' đã có trong bộ thẻ"` |
| `CollectionScreen.kt`, `WordwayTabsView.swift` | `"Tạo thẻ tay (ManualCard)"` / `"+ Thẻ tạo tay (ManualCard)"` | `"Tự tạo thẻ mới"` / `"+ Tạo thẻ"` |
| `PacksAndSettingsScreen.kt` | `"Lưu ý cấu hình (F-28): ..."` | `"Gợi ý cho thiết bị của bạn: ..."` |
| `PacksAndSettingsScreen.kt`, `WordwayTabsView.swift` | `"Chế độ xử lý (ProcessingMode — F-33/F-34)"` | `"Chế độ xử lý AI"` |
| `PacksAndSettingsScreen.kt` | `"Rút đồng ý Cloud & quay về Offline (EC-27)"` | `"Tắt AI đám mây & chỉ dùng ngoại tuyến"` |
| `PacksAndSettingsScreen.kt` | `"Tự lưu Thẻ ứng viên đơn (F-25)"` | `"Tự lưu khi chỉ gợi ý 1 từ"` |
| `PacksAndSettingsScreen.kt` | `"Tiết kiệm pin — nén ảnh 720px (F-31)"` | `"Tiết kiệm pin khi xử lý ảnh"` |
| `PacksAndSettingsScreen.kt` | `"Tự động đọc Phản hồi (F-20)"` | `"Tự động đọc câu trả lời"` |
| `PacksAndSettingsScreen.kt`, `WordwayTabsView.swift` | `"Quản lý Gói mô hình 3 lớp (F-27)"` | `"Gói học ngoại tuyến"` |
| `PacksAndSettingsScreen.kt`, `WordwayTabsView.swift` | `"Đồng ý xử lý Cloud (F-34)"` | `"Bật xử lý AI đám mây?"` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"Moments chỉ dành cho người học từ 16 tuổi trở lên (F-84)"` | `"Moments dành cho người học từ 16 tuổi trở lên"` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"3 Moment chờ gửi lại khi có mạng (EC-36)"` | `"3 khoảnh khắc sẽ tự gửi khi có mạng"` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"ManualCard không thể đăng công khai. Bắt buộc làm mờ khuôn mặt/biển số & qua kiểm duyệt tự động (F-91)."` | `"Chỉ thẻ chụp bằng camera mới đăng lên Khám phá. Ảnh luôn được làm mờ khuôn mặt & biển số."` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"Discover Cộng đồng (F-87)"` / `"Bật Discover Cộng đồng (F-87)"` | `"Khám phá cộng đồng"` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"— Bộ sưu tập không rời máy (F-89). Chỉ có Lưu & Báo cáo (F-90)."` | `"Tắt mặc định. Bộ thẻ luôn ở trên máy bạn — chỉ hỗ trợ Lưu & Báo cáo."` |
| `MomentsScreen.kt`, `WordwayTabsView.swift` | `"Xóa tài khoản Moments (F-85)"` | `"Xóa hồ sơ Moments"` |
| `WordwayStore.swift` | `"Không thể đăng công khai (ManualCard không hỗ trợ Discover — F-86)."` | `"Thẻ tự tạo chỉ lưu riêng tư, chưa hỗ trợ đăng lên Khám phá."` |

---

## 6. Actionable Wordway Craft Upgrade Checklist

Use this prioritized checklist to guide upcoming Compose (`mobile/androidApp`) and SwiftUI (`mobile/iosApp`) polish passes.

### P0 — Foundation & Accessibility Blockers (Immediate High-Impact Polish)
- [ ] **Fix WCAG Color Tokens** in `WordwayTheme.kt` and `WordwayTheme.swift`:
  - Eliminate `#FFFDFA` on `#FF9D4D` (`2.03:1` FAIL); split `BrandTangerine (#FF9D4D)` (dark ink `#211B18`, `8.25:1`) from `ActionOrangePrimary (#C24E00)` (white ink `#FFFFFF`, `4.79:1`).
  - Upgrade `ForestGreen` `#399854` → `ActionGreenPrimary #24783C` (`5.49:1` with white, `4.88:1` on `#E7F5EC`), `DangerRed` `#D9483B` → `DangerPrimary #C43327` (`5.45:1`), and add `BorderInteractive #8D8074` (`3.78:1`, SC 1.4.11) + 3-Band PAM tokens (`#1E6B35/#E7F5EC`, `#8C4A00/#FFF3DB`, `#B42318/#FDECEC`).
- [ ] **Bundle & Wire Vietnamese-First Type System**:
  - Bundle **Nunito** (700/800) + **Be Vietnam Pro** (400/500/600/700) (or **Plus Jakarta Sans** variable) in `res/font/` (Android) and `Info.plist` / `Resources/Fonts/` (iOS).
  - Apply the full type scale table (Section 1.3), enforce `≥ 1.50×` line-height on Vietnamese body copy, enforce `11sp/11pt` minimum label size, and enable `tnum` / `.monospacedDigit()` on all counters, percentages, and timers.
  - Visually QA against the stress string: `"Tiếng Việt: ế ữ ộ ẳ Ắ ặ Ổ — 09:45 · 86% · 12 thẻ"` across standard and `1.3×` Dynamic Type / Font Scale.
- [ ] **Purge All Internal PRD & Engineering Codes From UI Copy**:
  - Apply Section 5.2 rewrites across `AskScreen.kt`, `CollectionScreen.kt`, `PacksAndSettingsScreen.kt`, `MomentsScreen.kt`, `WordwayTabsView.swift`, and `WordwayStore.swift`.
  - Add a CI/review grep guard confirming zero user-visible matches for `F-[0-9]{2}|EC-[0-9]{2}|ManualCard|ProcessingMode`.

### P1 — Tactile Components, Cards & Navigation Craft
- [ ] **Build Shared Tactile Button Components** (`WordwayPrimaryButton`, `WordwaySecondaryButton`, `WordwayTonalChip`, `WordwayGhostButton`):
  - Implement 4dp 3D bottom lip + `translateY(+3dp)` press depression + causal platform haptics + `48dp`/`44pt` minimum touch targets.
  - Replace every raw `Button(..., containerColor = BrandOrange)` and unstyled `TextButton` across all screens.
- [ ] **Refactor Cards to 60-30-10 Elevated Warm-White Architecture**:
  - Remove full-orange (`#FF9D4D`) card fills and `#FFF2A6` yellow strips from `CollectionScreen.kt`, `AskScreen.kt` (`CardCandidates`), and `WordwayTabsView.swift`.
  - Apply `#FFFDF9` elevated cards, `1dp` `#EBE2D8` border, soft warm shadow, strict `4/8/12/16/20/24dp` spacing, and concentric corner radii (`r_inner = r_outer - padding`).
  - Upgrade Review (`ReviewScreen.kt`), Minigames (`ProgressAndPlayScreen.kt`), and Discover stack (`MomentsScreen.kt`) to the five concrete card patterns in Section 3.4, including photo bottom scrims and neutral stacked peek cards.
- [ ] **Upgrade `WordwayPillBottomBar`**:
  - Convert to a true floating `#FFFDF9` capsule (`34dp` outer / `28dp` concentric active pill), unify icon strokes (`2.0dp` Lucide / SF Symbols), separate active (`#B34700` on `#FFE6CF`) vs inactive (`#6E655E`), elevate the center Camera CTA (`52dp` tactile circle with `#FFFDF9` halo), bump nav labels to `11sp/11pt`, and hide bar during full-bleed camera capture / modal sheets.

### P2 — Camera-First Immersion & Motion Polish
- [ ] **Rebuild Camera Ask as Full-Bleed Dark Viewfinder + Results Bottom Sheet** (`AskScreen.kt`, `WordwayTabsView.swift`):
  - Replace the boxed cream camera container with a full-bleed `#14110F` preview, top frosted floating status/flash chips *(legacy scenario chips removed per `ADR-0013`)*, ergonomic `76dp` concentric double-ring shutter dock, and draggable `#FFFDF9` results bottom sheet keeping the captured photo pinned above streaming bilingual cards.
- [ ] **Self-QA Micro-Craft Pass (Duolingo Dogfooding Standard)**:
  - Verify light-contrast legibility on bright sunlit photos (scrim check), test one-handed thumb reach on 6.1" and 6.7" screens, verify 3-Band PAM chips in greyscale/colorblind simulation (icon + text clarity), and verify zero clipped Vietnamese diacritics at largest system accessibility text sizes.

---

## 7. Primary Source Reference Index

- **Typography & Vietnamese Font Engineering**
  - Google Fonts Guide — Vertical Metrics (`Abreveacute` `U+1EAE`, `USE_TYPO_METRICS`, `WinAscent`/`WinDescent`, `LineGap = 0`): https://googlefonts.github.io/gf-guide/metrics.html
  - Google Fonts Guide — Diacritic Marks (`mark`, `mkmk`, `top_viet` anchors, stacked diacritics): https://googlefonts.github.io/gf-guide/diacritics.html
  - Google Fonts Knowledge (line-height, diacritics, tabular figures): https://fonts.google.com/knowledge
  - Google Fonts Official Specimens (SIL OFL 1.1):
    - Be Vietnam Pro: https://fonts.google.com/specimen/Be+Vietnam+Pro
    - Nunito: https://fonts.google.com/specimen/Nunito
    - Plus Jakarta Sans: https://fonts.google.com/specimen/Plus+Jakarta+Sans
    - Quicksand: https://fonts.google.com/specimen/Quicksand
    - Lexend: https://fonts.google.com/specimen/Lexend
- **W3C Accessibility & Contrast Standards**
  - W3C WCAG 2.2 Specification (SC 1.4.3 Contrast Minimum, SC 1.4.11 Non-text Contrast, SC 2.5.8 Target Size Minimum, Relative Luminance Formula): https://www.w3.org/TR/WCAG22/
- **Apple Human Interface Guidelines (HIG)**
  - Typography & Dynamic Type (`SF Pro Rounded`, 17pt body, 11pt minimum, tabular digits): https://developer.apple.com/design/human-interface-guidelines/typography
  - Buttons (`44×44pt` minimum hit region, hierarchy, states): https://developer.apple.com/design/human-interface-guidelines/buttons
  - Layout (visual hierarchy, spacing, safe areas, concentric corner geometry): https://developer.apple.com/design/human-interface-guidelines/layout
  - Color (semantic roles, brand restraint, contrast): https://developer.apple.com/design/human-interface-guidelines/color
  - Tab Bars (navigation vs actions, clarity): https://developer.apple.com/design/human-interface-guidelines/tab-bars
  - Materials (translucent floating surfaces & chrome): https://developer.apple.com/design/human-interface-guidelines/materials
  - Playing Haptics (causal tactile feedback patterns): https://developer.apple.com/design/human-interface-guidelines/playing-haptics
  - Camera Control & Photo Capture (uncluttered preview, minimal overlays): https://developer.apple.com/design/human-interface-guidelines/camera-control
  - Sheets (modal/draggable bottom sheets): https://developer.apple.com/design/human-interface-guidelines/sheets
  - Writing (avoiding technical/statistical jargon, concise UI copy): https://developer.apple.com/design/human-interface-guidelines/writing
  - Apple Design Awards (Duolingo 2023 Delight & Fun winner; Headspace 2022/2023 finalist): https://developer.apple.com/design/awards/
- **Material Design 3 & M3 Expressive**
  - Material 3 / M3 Expressive Hub: https://m3.material.io/
  - M3 Typography Type Scale Tokens & Applying Type (5 roles, emphasized variants, tabular figures): https://m3.material.io/styles/typography/type-scale-tokens
  - M3 Color Roles (neutral surface containers vs accent roles): https://m3.material.io/styles/color/roles
  - M3 Shape Scale Tokens: https://m3.material.io/styles/shape/shape-scale-tokens
  - M3 Button Specs & Guidelines (32/40/48/56/64dp sizes, `48×48dp` touch target, shape morphing): https://m3.material.io/components/buttons/specs
  - M3 Cards Guidelines (elevated, filled, outlined containment): https://m3.material.io/components/cards/guidelines
  - M3 Navigation Bar Guidelines: https://m3.material.io/components/navigation-bar/guidelines
  - M3 Toolbars (Docked & Floating Pill Toolbars): https://m3.material.io/components/toolbars/guidelines
  - M3 Bottom Sheets Guidelines: https://m3.material.io/components/bottom-sheets/guidelines
  - M3 Content Design — Writing (concise, sentence case, jargon-free microcopy): https://m3.material.io/foundations/content-design/writing/overview
  - Google Design (M3 Expressive UX & eye-tracking research — up to 4× faster primary action recognition): https://design.google/
- **Consumer Learning & Camera-First Product Primary Sources**
  - Duolingo Design Guidelines Hub: https://design.duolingo.com/
  - Duolingo Blog — *Shape language: Duolingo's art style*: https://blog.duolingo.com/shape-language-duolingos-art-style/
  - Duolingo Blog — *Elevating craft: How we refreshed our core tabs* (whitespace, type restraint, cross-tab consistency, self-QA): https://blog.duolingo.com/redesigning-duolingo-core-tabs/
  - Google Keyword Blog — *Go beyond the search box: Introducing multisearch* (Google Lens viewfinder + swipe-up bottom sheet + multimodal refinement): https://blog.google/products/search/go-beyond-the-search-box-introducing-multisearch/
  - Google Keyword Blog — *Search your world, any way and anywhere* (Google Lens visual search UX): https://blog.google/products/search/search-your-world-any-way-and-anywhere/
  - Drops Official Product Site (Google Play Best App visual vocabulary cards & gamified color-coding): https://languagedrops.com/
