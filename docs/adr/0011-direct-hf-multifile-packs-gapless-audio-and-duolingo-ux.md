# Direct Multi-File HuggingFace Speech Packs, Gapless Hardware BGM & Duolingo UX Polish

> **Partially superseded by `ADR-0012` and `ADR-0013`**: `Scenario` (`Hội thoại tình huống`) is removed completely, `Chụp` is elevated as a focal center button on the docked bottom bar, `VieNeu-TTS` is removed from the mobile catalog, and Android `AudioTrack` `MODE_STATIC` initialization and BGM gain are refined in `ADR-0013`.

We extend `ModelPack` transfers to support direct multi-file HuggingFace downloads (`MULTI_FILE_MANIFEST`), replace `MediaPlayer` BGM looping with sample-accurate hardware `AudioTrack` looping plus soft TTS ducking, and refine Wordway's navigation bar, camera `Nhập` dock, onboarding account fork, and Moments auth layout against Duolingo iOS references.

## Considered Options

- **Keep `ZIP_ARCHIVE` with `requiresCustomMirror = true` for ONNX speech packs**: Forces every learner and developer to run a private mirror server before downloading speech packs, breaking the one-tap offline experience established by Gemma 4.
- **Keep `MediaPlayer.isLooping = true` with 6-second WAV + hard-pause on TTS**: NuPlayer introduces 50–150 ms loop gaps on raw WAV, and hard-pausing BGM on every spoken minigame word cuts the melody every 1–3 seconds.
- **Keep floating pill bottom bar + white modal `Nhập` composer + nested-card Moments auth**: Wastes ~30 dp viewport height, drops the bottom bar abruptly when switching to `AskInputStyle.TEXT`, buries Email OTP behind an extra toggle, and omits the 4-color Google mark.

## Consequences

- **Direct 1-tap ONNX speech packs (`MULTI_FILE_MANIFEST`)**: `ModelPackDescriptor` adds `remoteFiles: List<ModelPackRemoteFile>` with real public HuggingFace `resolve/main/...` URLs and pinned SHA-256 hashes for all 4 speech packs (`csukuangfj/sherpa-onnx-zipformer-vi-int8-2025-04-20`, `csukuangfj/sherpa-onnx-whisper-base` INT8, `pnnbao-ump/VieNeu-TTS-v3-Turbo/onnx_int8`, `Supertone/supertonic-3`), setting `requiresCustomMirror = false`. `ModelPacksModule` downloads files sequentially with HTTP Range resume, aggregated progress, per-file SHA-256 verification, and atomic `manifest.json` + `.wordway-verified-sha256` generation (optional mirror override remains supported).
- **Gapless BGM & soft TTS ducking**: `scripts/generate-sound-assets.py` synthesizes a longer (13.71 s, 8-bar) phase-continuous loop with zero fade-out/fade-in seam while keeping total audio assets `< 500 KiB` per platform. Android plays BGM via `AudioTrack` `MODE_STATIC` + `setLoopPoints(0, totalFrames, -1)` for hardware zero-gap looping; `AudioFeedbackCoordinator` softly ducks BGM (~20% volume, continuous playback) during TTS while pausing BGM strictly during Microphone ASR, and restores BGM cleanly when returning to Onboarding/Play after backgrounding.
- **Duolingo-aligned navigation, camera, onboarding & Moments auth**:
  - **Bottom bar**: Edge-to-edge docked bar with `2 dp` top border, 5 chunky multi-tone Wordway icons, and `2 dp` bordered active rounded-square tiles (dark-glass adaptation on Camera).
  - **Camera (`AskInputStyle`)**: Removes `Tình huống` (`Scenario`) from Camera (moving entry into `Chơi`); keeps the bottom bar visible when selecting `Nhập` (hiding only when IME or results open), aligns `Nhập` to the same dark-glass dock chrome as `Chụp`/`Nói`, and preserves the live viewfinder reticle.
  - **Onboarding & Moments Auth**: Adds optional 2-card Offline vs. Moments (`16+`) choice at the end of Onboarding (gated on `enableMoments`, preserving `ADR-0004`) plus returning-user sign-in shortcut on Step 1 and uncluttered single-decision Level/Persona steps; redesigns Moments auth on a clean canvas with `"Đăng ký (16+)" | "Đăng nhập"`, always-visible Email OTP + `Ngày / Tháng / Năm` input at top, `"— hoặc —"` divider, and separated white tactile Google button with full 4-color `"G"` vector (paired equally with `apple.logo` SIWA on iOS per Guideline 4.8).
  - **Learning loops**: Adds Duolingo-style sticky bottom feedback trays in standard Minigames (excluding timed `Arcade Blitz`), focused Review chrome (`×` + 3D progress bar, hidden bottom bar), and a clean Home top status strip with quest progress bars.
