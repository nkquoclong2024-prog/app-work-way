import Foundation
import SwiftUI
import WordwayShared

/// Thin SwiftUI state bridge subscribing to KMP `WordwayViewModel.uiState` via SKIE (ADR-0001).
@MainActor
final class WordwayStore: ObservableObject {
    let viewModel: WordwayViewModel
    let tts = IosTextToSpeechAdapter()
    private let deviceProbe = IosDeviceCapabilityProbe()
    private var stateTask: Task<Void, Never>?

    @Published var uiState: WordwayUiState
    @Published var selectedPhotoUri: String? = "demo://photos/cup.jpg"
    @Published var activeScenarioCode: String?
    @Published var activeScenarioSessionId: String?
    @Published var streamedSegments: [ResponseSegment] = []
    @Published var completedResponse: Response?
    @Published var candidates: [CardCandidate] = []
    @Published var statusNotice: String?
    @Published var isStreaming: Bool = false

    init(databaseName: String = "wordway.db") {
        let vm = WordwayIosFactory.shared.createOfflineDemoViewModel(databaseName: databaseName)
        self.viewModel = vm
        self.uiState = vm.uiState.value

        if vm.uiState.value.activeTrack == nil {
            vm.createTrack(
                targetLanguage: TargetLanguageCode.en,
                level: Level.a2,
                dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                activate: true
            )
        }
        _ = vm.assessDevice(
            capabilities: deviceProbe.probe(),
            thresholds: DeviceTierThresholds.companion.DEFAULT
        )
        self.uiState = vm.uiState.value

        stateTask = Task { [weak self] in
            guard let self else { return }
            for await nextState in vm.uiState {
                self.uiState = nextState
            }
        }
    }

    deinit {
        stateTask?.cancel()
        viewModel.close()
    }

    func startScenario(_ scenario: CuratedScenario) {
        let res = viewModel.startScenarioSession(scenarioCode: scenario.code, trackId: nil)
        if let ok = res as? CoreResultSuccess<ScenarioSession> {
            activeScenarioCode = scenario.code
            activeScenarioSessionId = ok.value?.id
            statusNotice = "Đã mở kịch bản '\(scenario.titleVi)' (không cần ảnh)."
        }
    }

    func endScenario() {
        if let sid = activeScenarioSessionId {
            _ = viewModel.completeScenarioSession(sessionId: sid)
        }
        activeScenarioCode = nil
        activeScenarioSessionId = nil
    }

    func drainQueuedAsks() {
        Task {
            _ = try? await viewModel.drainQueuedAsks()
        }
    }

    func streamAsk(questionText: String) {
        Task {
            isStreaming = true
            streamedSegments = []
            completedResponse = nil
            candidates = []
            statusNotice = nil
            tts.missingVoiceWarnings = []

            let flow = viewModel.streamAsk(
                questionText: questionText,
                audioUri: nil,
                photoUri: activeScenarioSessionId == nil ? selectedPhotoUri : nil,
                scenarioId: activeScenarioSessionId,
                trackId: nil,
                processingMode: uiState.processingMode,
                isOffline: false
            )

            for await event in flow {
                switch onEnum(of: event) {
                case .segment(let segEvent):
                    streamedSegments.append(segEvent.segment)
                    if tts.autoPlay {
                        tts.speak(text: segEvent.segment.text, language: segEvent.segment.lang)
                    }
                case .responseCompleted(let respEvent):
                    completedResponse = respEvent.response
                case .cardCandidatesReady(let candEvent):
                    candidates = candEvent.candidates
                case .completed(let doneEvent):
                    completedResponse = doneEvent.outcome.response
                    candidates = doneEvent.outcome.cardCandidates
                case .queued:
                    statusNotice = "Đang ngoại tuyến ở Chế độ Cloud — đã xếp vào hàng đợi."
                case .failed(let failEvent):
                    statusNotice = "Không thể xử lý lượt hỏi: \(failEvent.error)"
                }
            }
            isStreaming = false
        }
    }

    func saveCandidate(_ candidate: CardCandidate) {
        let result = viewModel.saveCardCandidate(
            candidate: candidate,
            photoUri: selectedPhotoUri,
            tripId: nil,
            origin: CardOrigin.ai,
            sourceSender: nil,
            resolution: DuplicateResolutionPromptOnSenseMismatch.shared
        )
        if result is CoreResultSuccess<SaveCardOutcome> {
            statusNotice = "Đã lưu thẻ '\(candidate.term)'."
        }
    }

    func freeStorageBytes() -> Int64 {
        let homeUrl = URL(fileURLWithPath: NSHomeDirectory())
        let values = try? homeUrl.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? 0
    }
}
