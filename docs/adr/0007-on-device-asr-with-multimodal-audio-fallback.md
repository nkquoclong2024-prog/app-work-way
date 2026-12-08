# OS On-Device ASR Primary with Gemma 4 Multimodal Audio Fallback for Point & Speak Asks

Wordway captures real spoken questions during Point & Speak camera `Ask` flows using native OS on-device speech recognition (Android `SpeechRecognizer` / ML Kit ASR and iOS `SFSpeechRecognizer`) for real-time viewfinder transcription, and falls back automatically to passing recorded audio bytes directly into Gemma 4 via LiteRT-LM multimodal audio input (`Content.AudioBytes`) whenever OS offline speech packs are unavailable.

## Considered Options

- **Bundling a dedicated offline Whisper / Sherpa ASR binary**: Guarantees uniform transcription across every Android OEM, but adds 150–400 MB of extra model weight, duplicates audio encoding already present in Gemma 4 multimodal weights, and increases memory pressure on 6–8 GB RAM devices.
- **Audio-only direct to Gemma 4 without OS ASR**: Keeps binary footprint minimal, but loses real-time live transcript feedback on the camera viewfinder while the Learner is speaking and increases time-to-first-token on CPU backends.
- **Cloud-only ASR**: Breaks Wordway's offline-first and privacy-by-default guarantee (`ADR-0002`, `ADR-0003`).

## Consequences

- `Ask` voice capture actually understands the Learner's spoken question alongside the live camera frame instead of submitting hardcoded placeholder prompts.
- Viewfinder UX displays live dictation feedback immediately when OS offline ASR is present, while staying 100% functional offline on emulators or OEM devices missing OS speech packs via Gemma 4 audio fallback.
- Pronunciation evaluation (`PronunciationAssessment`) remains strictly decoupled from ASR transcription confidence per `GLOSSARY.md`.
