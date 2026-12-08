# M0 On-Device Hardware Benchmark Protocol (Issue #7)

This protocol measures real-world hardware behavior across the **5–8 device Vietnam target matrix** so downstream M0 architecture decisions can close cleanly:
- **#8**: Final 3-tier `ModelPack` composition, per-language ASR fallbacks (`ja`/`ko`/`zh`/`fr`), and OS-specific `DeviceTier` (`A`/`B`/`C`) thresholds in `DeviceTierClassifier.kt`.
- **#9**: Offline quantized PAM feasibility vs Cloud-only PAM and Vietnamese calibration dataset scope.
- **#10**: Final Cloud GPU provider, API PaaS host, and NFR latency/cost targets.

## 1. Target Device Matrix (5–8 Physical Phones)

| Slot | Platform | Target Segment | Example Hardware | Primary Risk Being Measured |
| :--- | :--- | :--- | :--- | :--- |
| 1 | Android | Entry / Tier-C baseline | 4–6 GB RAM (Samsung A15 / Redmi Note 12) | Peak RAM OOM & Tier-C inline TTS switching |
| 2 | Android | Vietnam Mid-range (Tier-B) | 6 GB RAM (Redmi Note 13 / OPPO A-series) | TTFA latency & thermal throttling without flagship NPU |
| 3 | Android | Upper Mid-range (Tier-A/B) | 8 GB RAM (Samsung A55 / Pixel 7a) | Threshold calibration for `DeviceTier.A` vs `B` |
| 4 | Android | Flagship (Tier-A + AICore) | 12 GB RAM (Pixel 9 / Galaxy S24+) | Best-case LiteRT vs optional AICore delta |
| 5 | iOS | 6 GB RAM (Tight Jetsam) | iPhone 13 Pro / iPhone 14 / iPhone 15 | **iOS Jetsam per-process memory ceiling** |
| 6 | iOS | 8 GB RAM (Tier-A) | iPhone 15 Pro / iPhone 16 | Concurrent VLM + ASR + TTS (+ optional PAM) headroom |

*(Add 1–2 additional devices if available to cover iOS 17+ entry devices or Dimensity mid-range Android SoCs.)*

## 2. Six Required Measurements (Matching Issue #7)

1. **Offline Time-to-First-Audio (TTFA `P50` / `P90`) & Peak RAM**:
   - Run 20 visual asks (`1080px` compressed photo + 3s Vietnamese voice prompt) using the shortlisted LiteRT/MediaPipe VLM + ASR + TTS stack (`#2`, `#3`).
   - Record every ask's `ttfa_ms` (button release → first TTS audio frame) and peak PSS/footprint `peak_ram_mb`.
2. **iOS Jetsam Ceiling (`6 GB` vs `8 GB` iPhones)**:
   - Measure `os_proc_available_memory()` at startup (`ios_jetsam_limit_mb`) and verify whether loading VLM + ASR + TTS (+ optional PAM) triggers a Jetsam termination (`jetsam_oom_killed`).
3. **ASR Accuracy (Vietnamese WER + 5 Target Languages)**:
   - Evaluate 30 Vietnamese utterances in quiet room (`< 40 dB`) and cafe noise (`~65 dB`) → record `vi_asr_wer_quiet` and `vi_asr_wer_noisy`.
   - Score qualitative accuracy (`PASS` / `FALLBACK_OS` / `FALLBACK_KEYBOARD`) across `en`, `ja`, `ko`, `zh`, `fr`.
4. **10-Minute Continuous Soak**:
   - Execute 1 ask every 20 seconds for 10 minutes (30 asks). Record `soak_10m_battery_drop_pct` and whether thermal throttling caused TTFA > 1.5× baseline (`soak_10m_thermal_throttled`).
5. **Tier-C Inline Bilingual TTS Switching**:
   - Play 10 bilingual `Response` utterances mixing `vi` + target language segments on Tier-C devices. Record `tier_c_inline_tts_ok` (`false` triggers server-synthesized audio fallback in Cloud Mode per PRD §7.4).
6. **Cross-Platform Output Drift (`EC-34`)**:
   - Compare outputs on the same 15 photo+prompt pairs across Offline Android, Offline iOS, and Cloud. Record `cross_platform_drift_pass_rate` (fraction producing equivalent canonical terms and valid schema).

## 3. Recording & Summarizing Results

1. Copy [template-run.json](./template-run.json) into `docs/benchmarks/runs/<date>-matrix.json` and fill real measurements (`"template": false`).
2. Generate the Markdown decision table:
   ```bash
   inference/.venv/bin/python scripts/summarize-m0-benchmarks.py docs/benchmarks/runs/<date>-matrix.json
   ```
3. Paste the generated Markdown summary into Issue `#7`, then run `/grill-me` on `#8`, `#9`, and `#10` to lock final thresholds in `DeviceTierClassifier.kt` and `ModelPackCatalog`.
