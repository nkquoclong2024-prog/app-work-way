import SwiftUI
import WordwayShared

@main
struct WordwayApp: App {
    private let viewModel = WordwayIosFactory.shared.createViewModel(
        databaseName: "wordway.db",
        engine: nil
    )

    var body: some Scene {
        WindowGroup {
            let state = viewModel.uiState.value
            Text("Wordway Core (\(state.learner.nativeLanguage.isoCode))")
                .padding()
        }
    }
}
