# Real ONNX Speech Pipelines, Static AudioTrack BGM Fix, Scenario Removal, Card Photo Editing & 3D Dotted-Sphere Thinking UX

We replace the placeholder single-tensor ONNX speech runner on Android with real multi-model `onnxruntime-android` inference pipelines (`Supertonic 3` 4-model flow-matching TTS across all 6 languages including Vietnamese, `Zipformer-vi` 80-mel Kaldi Fbank RNN-T ASR, and `Whisper-base` 80-mel Log-Mel KV-cache ASR with RMS-VAD auto-endpointing), remove `VieNeu-TTS` from the mobile download catalog, surface 1 TTS + 1 ASR download directly inside Onboarding, fix Android `AudioTrack` `MODE_STATIC` initialization and audible BGM gain, remove `Scenario` (`Hội thoại tình huống`) end-to-end, elevate the center `Chụp` button in the bottom bar, add in-place Card Detail photo/sticker editing, and replace edge-glow thinking animation with a 3D Fibonacci dotted-sphere particle orb.

## Considered Options

- **Keep toy single-tensor `entry_model` probing and `VieNeu-TTS` in the mobile catalog**: Causes every downloaded speech pack to throw `OrtException` on real weights and silently fall back to OS TTS/ASR, while `VieNeu-TTS` requires a heavy Qwen3 autoregressive + `.npz` codec runtime redundant with `Supertonic 3`'s native Vietnamese (`vi`) + 5-language support.
- **Add `sherpa-onnx` native AAR alongside `onnxruntime-android`**: Duplicates `libonnxruntime.so` inside the APK and introduces JitPack supply-chain risk when all 3 selected models run directly on our already-bundled MIT `onnxruntime-android:1.22.0` runtime.
- **Keep `AudioTrack` `STATE_INITIALIZED` check before `write()`**: On Android AOSP, `MODE_STATIC` tracks start in `STATE_NO_STATIC_DATA` (`2`) and transition to `STATE_INITIALIZED` (`1`) only after PCM data is written, causing 100% BGM failure on real devices.
- **Keep `Scenario` (`Hội thoại tình huống`) and flat center `Chụp` tab + screen-edge glow**: Maintains unused multi-turn plumbing across SQLDelight/KMP/Cloud/UI, under-emphasizes the core `Chụp` action, and leaves AI thinking less iconic than a centered 3D particle sphere.

## Consequences

- **Real Multi-Model ONNX Speech on Android + Onboarding Speech Downloads (Partially supersedes `ADR-0010`)**:
  - Android implements real multi-model inference on `onnxruntime-android:1.22.0` for `tts-supertonic3-multilang-v1` (`unicode_indexer.json` + `voice_styles/{F1,M1}.json` + `duration_predictor.onnx` → `text_encoder.onnx` → flow-matching `vector_estimator.onnx` → `vocoder.onnx` → 44.1 kHz `AudioTrack` PCM), `asr-zipformer-vi-30m-v1` (80-mel Kaldi Fbank + `encoder`/`decoder`/`joiner` RNN-T + `tokens.txt`), and `asr-whisper-base-multilang-v1` (80-mel Log-Mel + `base-encoder`/`base-decoder` KV-cache + `base-tokens.txt`), with RMS-VAD auto-endpointing on ASR, auto-activation upon download completion, explicit error telemetry (no silent swallow), and a Settings `"Nghe thử"` test button.
  - `tts-vieneu-v3-nano-vi-v1` is removed from the mobile download catalog so every downloadable mobile speech pack runs real ONNX on Android (iOS keeps its zero-SPM OS speech fallback until an `onnxruntime_objc` XCFramework is explicitly linked).
  - Onboarding `AI_SETUP` presents core Gemma 4 alongside 1 TTS (`Supertonic 3`) and 1 ASR (`Zipformer-vi` or `Whisper-base`) download card with optional skip/Cloud continuation.
- **Fixed `AudioTrack` `MODE_STATIC` BGM & Audible Gain**:
  - `AndroidSoundEffectsAdapter` checks `track.state != AudioTrack.STATE_UNINITIALIZED` before `write()`, verifies `STATE_INITIALIZED` after loading all PCM bytes, configures `setLoopPoints(0, totalFrames, -1)`, and handles playback recovery without wedging `AudioFeedbackCoordinator`.
  - Raises default BGM gain to `0.45f` (soft TTS ducking `0.10f` ~22%) across Android and iOS while keeping BGM scoped to Onboarding and active Minigames.
- **Focal Center `Chụp` Button in Docked Bottom Bar (Supersedes `ADR-0011` flat equal-height bar)**:
  - Elevates the `Chụp` tab into a prominent `54×54 dp/pt` burnt-orange 3D focal button protruding `10 dp/pt` above the docked bottom bar with a crisp `28 dp/pt` white camera icon and spring press feedback across both 5-tab (`enableMoments == true`) and 4-tab (`enableMoments == false`) layouts.
- **Complete `Scenario` Removal (`6.sqm`)**:
  - Removes `Scenario` (`Hội thoại tình huống`) across Android/iOS UI, KMP (`CuratedScenarioCatalog` deleted after relocating `OfflineAsrStrategy` to `core.speech`), SQLDelight (`ScenarioSessions.sq` deleted, `Asks.sq` updated, forward-only `6.sqm` migration), Cloud OpenAPI (`cloud-v1.yaml`), Cloud server, Python inference worker, `GLOSSARY.md`, `PRD-WordWay.md`, and release guardrails.
- **In-Place Card Detail Photo & `ObjectSticker` Editing**:
  - Adds `"Đổi ảnh"` on Card Detail (`CollectionScreen` & `CollectionTabView`) supporting editing the current photo, picking from Gallery, or capturing a new photo, routing through `WordwayPhotoCropSheet` with both `"Cắt ảnh tròn"` and `"Tách nhãn dán vật thể"` parity on Android & iOS, persisting via `CardsModule.addPhotoToCard(..., setAsCover = true)` with immediate UI refresh.
- **3D Fibonacci Dotted-Sphere Thinking Animation (Supersedes `ADR-0012` screen-edge glow)**:
  - Replaces `WordwayThinkingEdgeGlowOverlay` with a centered 60 fps 3D Fibonacci dotted-sphere particle orb (~180 perspective-projected warm-palette glowing dots rotating with breathing wave motion and Reduce Motion static fallback), paired with live KMP `ThinkingStage` status text and a clean bottom `"Hủy"` button.
