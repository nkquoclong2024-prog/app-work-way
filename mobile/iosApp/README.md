# Wordway iOS App Shell (`mobile/iosApp`)

SwiftUI offline learning shell linked against the KMP `WordwayShared` framework generated from `mobile/shared` (with SKIE bridging `StateFlow`, `Flow`, and sealed hierarchies to Swift per `ADR-0001`).

## Included Modules
- `WordwayApp.swift` & `WordwayStore.swift`: Thin `@MainActor` SwiftUI state bridge subscribing to `WordwayViewModel.uiState`.
- `WordwayIcons.swift`, `WordwayTheme.swift`, `WordwayLivingKit.swift` & `WordwayTabsView.swift`: 100% custom Storybook Tactile SwiftUI UI Kit (không dùng stock `Toggle`, `Picker`, `ProgressView`, `.roundedBorder` hay `.alert`) đồng bộ 1:1 với `docs/design/wordway-ui-kit.md` và Android: 21 vector icon thống nhất nét `2.2pt`, 5 tư thế linh vật Bé Cam trích từ Figma (`WordwayApp/Assets/mascot_*.png`), lớp cảnh nền đồi cỏ & sao lấp lánh, màn hình Splash & Loading `Play • Learn • Grow`, nút Loa/Mic tỏa sóng đồng tâm, nút con rùa `0.75x`, mặt sau thẻ cam nháy mắt, pháo sao ăn mừng, và màn thoát game đồi cỏ.
- `WordwayApp/Assets/`: 5 ảnh PNG nền trong suốt độ phân giải cao (`mascot_cards.png`, `mascot_headphones.png`, `mascot_mic.png`, `mascot_camera.png`, `mascot_book.png`). Đưa cả 5 ảnh vào Xcode Target Resources (hoặc Asset Catalog) cùng 6 font ở trên.
- `WordwayApp/Fonts/`: Bundled SIL OFL 1.1 static TTFs (`Nunito-Bold.ttf`, `Nunito-ExtraBold.ttf`, `BeVietnamPro-{Regular,Medium,SemiBold,Bold}.ttf`). Register these 6 filenames under `UIAppFonts` in your Xcode target `Info.plist`.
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
