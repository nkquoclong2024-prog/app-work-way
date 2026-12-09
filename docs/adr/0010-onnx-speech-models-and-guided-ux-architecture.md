# Shared ONNX Speech Models (TTS/ASR) and Guided Learning UX

> **Partially superseded by `ADR-0013`**: `VieNeu-TTS` is removed from the mobile download catalog in favor of real multi-model `onnxruntime-android` pipelines for `Supertonic 3` (covering Vietnamese + 5 target languages), `Zipformer-vi`, and `Whisper-base`.

We adopt a two-spec phased architecture (`Spec A`: guided UX overhaul, 3-style camera `AskInputStyle`, celebratory audio/haptics, and KMP speech/audio ports; `Spec B`: shared ONNX Runtime / `sherpa-onnx` TTS and ASR models across offline mobile and Cloud) so learners get immediate Duolingo-grade UX clarity while keeping mobile binaries GPLv3-free and RAM-safe alongside Gemma 4.

## Considered Options

- **Embed `VieNeu-TTS` (with `espeak-ng`) + `NVIDIA Parakeet-CTC-0.6B-vietnamese` directly on mobile**: `espeak-ng` is GPLv3 (incompatible with Apple App Store and proprietary mobile distribution), and keeping a ~654 MB INT8 Parakeet checkpoint resident alongside Gemma 4 E2B (~2.5 GB) risks Android OOM and iOS Jetsam kills while covering only Vietnamese/English.
- **Cloud-only neural TTS/ASR with OS-only offline speech**: Avoids mobile complexity, but deprives offline learners of consistent cross-device Vietnamese ASR and neural multilingual pronunciation.
- **Ship UI/UX overhaul and native ONNX/C++ speech runtimes in one monolithic spec**: Mixes high-velocity Compose/SwiftUI UX iteration with multi-platform C++/ONNX native packaging and model download plumbing, delaying device testing.

## Consequences

- **Two-spec delivery**: `Spec A` ships first (6-step first-run onboarding with `onboarding_completed` via SQLDelight `3.sqm`, royalty-free synthesized SFX/fanfare + auto-ducking optional BGM, 5-group Android/iOS Settings parity, lesson/minigame completion celebration summaries, 3-style camera `AskInputStyle` (`PHOTO`/`VOICE`/`TEXT`), and KMP `SpeechRecognizerPort` + `SoundEffectsPort`). `Spec B` plugs real neural TTS/ASR backends into those ports and `ModelPack` storage.
- **GPLv3-free multilingual ONNX speech stack (`Spec B`)**: Both offline mobile and Python `wordway_inference` standardize on ONNX Runtime / `sherpa-onnx` (built without `espeak-ng`):
  - **TTS**: `Supertone/supertonic-3` ONNX (~99M params, Open RAIL-M, Unicode frontend with zero `espeak-ng`, covering all 6 Wordway languages `vi, en, ja, ko, zh, fr`) as the primary multilingual pack, plus optional `VieNeu-TTS v3-Nano` ONNX (48M params, ~280 MB, Apache 2.0, `sea-g2p`) for high-naturalness Vietnamese–English output.
  - **ASR**: `sherpa-onnx-zipformer-vi-30M-int8` (~70 MB, Apache 2.0, real-time Vietnamese) + `Whisper-base` INT8 ONNX (~100 MB, MIT, 6/6 languages) on mobile and Cloud, plus optional `NVIDIA Parakeet-CTC-0.6B-vietnamese` (NVIDIA Open Model License) as a high-accuracy Vietnamese Cloud backend.
- **RAM-safe `ModelPack` lifecycle & instant fallback**: `ModelPackStoragePort` extends to verified archive extraction (SHA-256 before atomic commit, `isExcludedFromBackup = true` on iOS). On <= 6 GB RAM devices, on-device ONNX speech sessions load on demand and release memory before Gemma 4 inference; OS TTS and OS ASR remain instant fallbacks whenever speech packs are not installed.
- **Canonical camera `AskInputStyle` & parity fixes (`Spec A`)**: Replaces ambiguous single-dock capture with explicit `Chụp` / `Nói` / `Nhập` (`AskInputStyle`) while preserving `ProcessingMode` as the sole `*Mode` identifier (`GLOSSARY.md`). Fixes Android late-frame capture on `Nói`, iOS missing-photo submission on `Nhập`, gallery auto-inference + return-to-live-camera parity, bottom-bar overlap on Camera, and missing Settings controls (`Level`, `Persona`, `DailyGoal`, `HandsFree`, TTS speed, audio/haptics, iOS `withdrawCloudConsent`).
