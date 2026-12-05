# LiteRT / MediaPipe as Primary Offline AI Runtime on Both Android and iOS

We standardize `LocalEngine` on LiteRT / MediaPipe across both Android and iOS, treating Google ML Kit GenAI / AICore on Android solely as an optional accelerator adapter for supported flagship devices.

## Considered Options

- **AICore / ML Kit GenAI primary on Android + LiteRT on iOS**: Follows the XR Language Teacher reference demo, but AICore is unavailable on the vast majority of mid-range Android phones in Vietnam (Xiaomi, OPPO, Samsung A-series with 6–8 GB RAM), forcing either a third offline pipeline or pushing most Android learners to Cloud Mode.
- **Cloud-only inference**: Eliminates on-device runtime complexity, but breaks core offline-first and privacy-by-default positioning and introduces unbounded per-ask GPU cost.

## Consequences

- Wordway manages its own 3-tier model pack distribution (core pack, on-demand per-target-language speech packs, optional PAM pack) with resumable chunked downloads and checksum verification on both platforms.
- Learners may install multiple Core Model variants (default `Gemma-4-E2B-it` for mid-range devices, optional `Gemma-4-E4B-it` recommended for `DeviceTier A` devices with >= 8 GB RAM), with strictly one Core Model active at a time.
- Model management exposes a real on-device Benchmark (measuring `TTFT`, decode `tok/s`, and RAM via LiteRT-LM telemetry) whose latency feeds back into `DeviceTier` recommendations without overriding the Learner's chosen `ProcessingMode`.
- Android and iOS run the same model family on the same primary runtime, reducing cross-platform response drift and simplifying parallel development from `M0`.
- `DeviceTier` thresholds must still be calibrated separately for Android (RAM/NPU) and iOS (per-process Jetsam memory limits / Apple Neural Engine) during `M0`.
