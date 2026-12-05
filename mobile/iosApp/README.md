# Wordway iOS App Shell (`mobile/iosApp`)

SwiftUI offline learning shell linked against the KMP `WordwayShared` framework generated from `mobile/shared` (with SKIE bridging `StateFlow`, `Flow`, and sealed hierarchies to Swift per `ADR-0001`).

## Included M1 Modules
- `WordwayApp.swift` & `WordwayStore.swift`: Thin `@MainActor` SwiftUI state bridge subscribing to `WordwayViewModel.uiState`.
- `WordwayTabsView.swift`: 4-tab SwiftUI UI (Ask with Offline Demo `F-30` & bilingual streaming TTS, Collection + `ManualCard`, FSRS-5 Review, Device Assessment & 3-tier `ModelPack` Manager + explicit Cloud consent `F-34`).
- `IosPlatformAdapters.swift`: Native `IosDeviceCapabilityProbe` (including `os_proc_available_memory()` Jetsam headroom), `IosTextToSpeechAdapter` (`AVSpeechSynthesizer` with missing-voice detection `EC-09`), and `IosPhotoCompressor` (`<= 1080px` / `<= 720px` + EXIF stripping `F-22`).

## Building & Verifying on macOS

1. Syntax-check Swift sources without requiring full Xcode:
   ```bash
   swiftc -parse mobile/iosApp/WordwayApp/*.swift
   ```
2. Compile the KMP iOS simulator target + SKIE Swift bridge:
   ```bash
   cd mobile
   ./gradlew :shared:compileKotlinIosSimulatorArm64
   ```
3. To build & run in the iOS Simulator with full Xcode installed:
   ```bash
   sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
   cd mobile && ./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
   ```
   Link `mobile/shared/build/bin/iosSimulatorArm64/debugFramework/WordwayShared.framework` into an iOS 16+ SwiftUI app target containing `mobile/iosApp/WordwayApp/*.swift`.
