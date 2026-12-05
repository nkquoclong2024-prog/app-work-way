import SwiftUI
import WordwayShared

@main
struct WordwayApp: App {
    @StateObject private var store = WordwayStore(databaseName: "wordway.db")

    var body: some Scene {
        WindowGroup {
            WordwayRootView(store: store)
        }
    }
}
