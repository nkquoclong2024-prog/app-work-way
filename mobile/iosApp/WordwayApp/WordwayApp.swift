import SwiftUI
import WordwayShared

@main
struct WordwayApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @State private var store = WordwayStore(databaseName: "wordway.db")

    var body: some Scene {
        WindowGroup {
            WordwayRootView(store: store)
                .onChange(of: scenePhase) { _, nextPhase in
                    switch nextPhase {
                    case .active:
                        store.setAppForeground(true)
                    case .inactive, .background:
                        store.setAppForeground(false)
                    @unknown default:
                        store.setAppForeground(false)
                    }
                }
        }
    }
}
