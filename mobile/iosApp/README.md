# Wordway iOS App Shell (`mobile/iosApp`)

Minimal SwiftUI host shell linking against the KMP `WordwayShared` framework generated from `mobile/shared` (with SKIE bridging `StateFlow` and sealed hierarchies to Swift).

## Building on macOS with Xcode

1. Ensure full Xcode is selected (`sudo xcode-select -s /Applications/Xcode.app/Contents/Developer`).
2. Build the KMP framework for simulator:
   ```bash
   cd mobile
   ./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
   ```
3. Open or generate the Xcode project targeting iOS 16+ and link `mobile/shared/build/bin/iosSimulatorArm64/debugFramework/WordwayShared.framework`.

> Note: Production SwiftUI screens, Camera/Audio adapters, Vision blurring, App Attest, and WidgetKit are out of scope for the foundation milestone (Issue #11).
