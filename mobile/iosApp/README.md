# Wordway iOS App Shell (`mobile/iosApp`)

SwiftUI offline-first learning shell linked against the KMP `WordwayShared.xcframework` generated from `mobile/shared` (with SKIE bridging `StateFlow`, `Flow`, and sealed hierarchies to Swift per `ADR-0001`).

## Included Modules
- `project.yml`: Declarative XcodeGen v2 project specification generating both `WordwayApp` (`com.wordway.app`) and `WordwayMomentWidgetExtension` (`com.wordway.app.MomentWidget`) with shared App Group `group.com.wordway.app`, Sign in with Apple & App Attest entitlements, required privacy usage strings, `wordway://moments` URL scheme, bundled fonts, mascot assets, and `PrivacyInfo.xcprivacy`.
- `WordwayApp/WordwayApp.entitlements` & `WordwayApp/WordwayMomentWidget.entitlements`: Signed capability declarations for App Group `group.com.wordway.app`, Sign in with Apple (`com.apple.developer.applesignin`), and App Attest (`com.apple.developer.devicecheck.appattest-environment`).
- `WordwayApp.swift` & `WordwayStore.swift`: Thin `@MainActor @Observable` SwiftUI state bridge subscribing to `WordwayCore`'s 5 domain slice `StateFlow`s (`learner`, `ask`, `cards`, `modelPacks`, `moments`) and wiring `HybridEngine` (`LocalEngine` + `CloudEngine`) and `HttpMomentsTransport` from `WordwayEndpointConfig` while defaulting 100% offline-first to `LocalEngine` + `InMemoryDemoMomentsTransport`.
- `WordwayIcons.swift`, `WordwayTheme.swift`, `WordwayLivingKit.swift` & `WordwayTabsView.swift`: 100% custom Storybook Tactile SwiftUI UI Kit đồng bộ 1:1 với `docs/design/wordway-ui-kit.md` và Android.
- `WordwayApp/Assets/` & `WordwayApp/Fonts/`: 11 ảnh linh vật Bé Cam độ phân giải cao (`mascot_*.png`) và 4 font SIL OFL 1.1 (`Nunito-{Bold,ExtraBold}.ttf`, `BeVietnamPro-{Regular,SemiBold}.ttf`), đã khai báo sẵn trong `UIAppFonts` của `project.yml`.
- `IosPlatformAdapters.swift`: Native `IosDeviceCapabilityProbe`, `IosTextToSpeechAdapter`, `IosPhotoCompressor`, `IosAudioRecorderAdapter`, `IosPrivacyBlurProcessor`, `IosDeviceIdStore`, `IosDeviceCheckAttestationProvider`, and `IosHttpTransport` (`URLSession` multipart/SSE Cloud client + JSON Moments client).

## Backend Endpoint Configuration (Offline-First by Default)

`WordwayEndpointConfig.fromBundleAndEnvironment()` reads optional backend URLs from `ProcessInfo.processInfo.environment` (taking precedence in Xcode Scheme Run Arguments) or `Bundle.main.infoDictionary` (populated from `project.yml` build settings):

| Variable / Info.plist Key | Default | Behavior |
|---|---|---|
| `WORDWAY_CLOUD_BASE_URL` | `""` | When blank, stays strictly offline (`LocalEngine`). When set (e.g. `https://cloud.wordway.app`), wires `HybridEngine(local, CloudEngine)` hitting `/api/cloud/v1` only when learner opts into Cloud `ProcessingMode`. |
| `WORDWAY_MOMENTS_BASE_URL` | `""` | When blank, uses `InMemoryDemoMomentsTransport` for local demo. When set (e.g. `https://moments.wordway.app`), wires `HttpMomentsTransport` hitting `/api/moments/v1`. |
| `WORDWAY_ATTESTATION_SECRET_DEV` | `""` | Optional staging HMAC secret (`ww-attest.<sha256>`). Leave empty in production so `IosDeviceCheckAttestationProvider` requires Apple App Attest and fails closed if unavailable (`ADR-0003`). |

## Generating the Xcode Project & Building on macOS

1. Syntax-check Swift sources without requiring full Xcode:
   ```bash
   swiftc -parse mobile/iosApp/WordwayApp/*.swift
   ```
2. Build `WordwayShared.xcframework` from `mobile/shared` (requires full Xcode):
   ```bash
   sudo xcode-select -s /Applications/Xcode.app/Contents/Developer
   cd mobile && ./gradlew :shared:assembleWordwaySharedReleaseXCFramework
   ```
3. Generate `Wordway.xcodeproj` with [XcodeGen](https://github.com/yonaskolb/XcodeGen):
   ```bash
   brew install xcodegen
   cd mobile/iosApp
   xcodegen generate
   ```
4. Open `mobile/iosApp/Wordway.xcodeproj` in Xcode (or build via `xcodebuild`), optionally overriding endpoints:
   ```bash
   xcodebuild \
     -project mobile/iosApp/Wordway.xcodeproj \
     -scheme WordwayApp \
     -configuration Debug \
     WORDWAY_CLOUD_BASE_URL="https://cloud.wordway.app" \
     WORDWAY_MOMENTS_BASE_URL="https://moments.wordway.app" \
     build
   ```
