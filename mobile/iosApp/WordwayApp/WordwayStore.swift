import Foundation
import SwiftUI
import WordwayShared

struct AskChatTurnItem: Identifiable {
    let id: Int
    let question: String
    let photoLabel: String?
    let segments: [ResponseSegment]
    let response: Response?
    let candidates: [CardCandidate]
}

/// Thin SwiftUI state bridge subscribing to KMP `WordwayViewModel.uiState` via SKIE (ADR-0001).
@MainActor
final class WordwayStore: ObservableObject {
    let viewModel: WordwayViewModel
    let endpointConfig: WordwayEndpointConfig
    private let backendHandle: WordwayIosBackendHandle
    private let httpTransport: IosHttpTransport
    private let attestationProvider: IosDeviceCheckAttestationProvider
    private let liteRtAdapter: IosLiteRtInferenceAdapter
    let tts = IosTextToSpeechAdapter()
    let cameraController = IosCameraController()
    let audioRecorder = IosAudioRecorderAdapter()
    let speechRecognizer = IosSpeechRecognizerAdapter()
    let modelPackDownloader: IosModelPackDownloader
    private let deviceProbe = IosDeviceCapabilityProbe()
    private var stateTask: Task<Void, Never>?

    @Published var uiState: WordwayUiState
    @Published var selectedPhotoUri: String? = nil
    @Published var activeScenarioCode: String?
    @Published var activeScenarioSessionId: String?
    @Published var streamedSegments: [ResponseSegment] = []
    @Published var completedResponse: Response?
    @Published var candidates: [CardCandidate] = []
    @Published var chatTurns: [AskChatTurnItem] = []
    @Published var lastAskedQuestion: String?
    @Published var statusNotice: String?
    @Published var isStreaming: Bool = false
    @Published var isProcessingPrivacyBlur: Bool = false
    private var nextChatTurnId: Int = 1
    @Published var latestInviteCode: String?
    @Published var sentMoments: [SentMomentItem] = []
    @Published var missingTrackMomentId: String?
    @Published var missingTrackLanguage: TargetLanguageCode?

    init(
        databaseName: String = "wordway.db",
        endpointConfig: WordwayEndpointConfig = WordwayEndpointConfig.fromBundleAndEnvironment()
    ) {
        let attestation = IosDeviceCheckAttestationProvider(
            devAttestationSecret: WordwayEndpointConfig.devAttestationSecret()
        )
        let resolvedConfig = WordwayEndpointConfig.companion.fromRaw(
            cloudBaseUrl: endpointConfig.cloudBaseUrl,
            momentsBaseUrl: endpointConfig.momentsBaseUrl,
            appVersion: endpointConfig.appVersion,
            attestationPlatform: endpointConfig.attestationPlatform ?? attestation.attestationPlatform,
            modelPackBaseUrl: endpointConfig.modelPackBaseUrl
        )
        let transport = IosHttpTransport(
            cloudBaseUrl: resolvedConfig.cloudBaseUrl ?? "",
            attestationPlatform: resolvedConfig.attestationPlatform ?? attestation.attestationPlatform
        )
        let downloader = IosModelPackDownloader(mirrorBaseUrl: resolvedConfig.modelPackBaseUrl)
        var resolvedViewModelRef: WordwayViewModel? = nil
        let inferenceAdapter = IosLiteRtInferenceAdapter(
            modelFileProvider: {
                let descriptor = resolvedViewModelRef?.activeCoreModelPackDescriptor()
                    ?? ModelPackCatalog.shared.descriptorFor(packId: ModelPackCatalog.shared.CORE_OFFLINE_PACK_ID)
                guard let descriptor else { return nil }
                return downloader.installedModelFile(descriptor: descriptor)
            }
        )
        #if DEBUG
        let allowDemoMomentsFallback = true
        #else
        let allowDemoMomentsFallback = false
        #endif
        let handle = WordwayIosFactory.shared.createConfiguredBackend(
            databaseName: databaseName,
            endpointConfig: resolvedConfig,
            cloudBridge: transport,
            momentsBridge: transport,
            deviceIdProvider: { IosDeviceIdStore.getOrCreateDeviceId() },
            attestationBridge: attestation,
            onDeviceInferenceBridge: inferenceAdapter,
            onDeviceInferencePort: nil,
            allowDemoFallback: false,
            allowDemoMomentsFallback: allowDemoMomentsFallback,
            localPhotoBytesLoader: { uri in
                IosHttpTransport.readLocalUriKotlinByteArray(uriString: uri)
            }
        )
        resolvedViewModelRef = handle.viewModel
        self.endpointConfig = handle.endpointConfig
        self.backendHandle = handle
        self.httpTransport = transport
        self.attestationProvider = attestation
        self.liteRtAdapter = inferenceAdapter
        self.modelPackDownloader = downloader
        let vm = handle.viewModel
        self.viewModel = vm
        self.uiState = vm.uiState.value

        let diskState = downloader.scanDiskState(descriptors: ModelPackCatalog.shared.entries)
        vm.reconcileModelPackStorage(
            installedPackIdsOnDisk: diskState.installedIds,
            partialBytesByPackId: diskState.partialBytes
        )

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
                self.syncWidgetCache(nextState.latestWidgetMoment)
            }
        }
    }

    deinit {
        modelPackDownloader.cancelAll()
        liteRtAdapter.close()
        stateTask?.cancel()
        viewModel.close()
    }

    func startScenario(_ scenario: CuratedScenario) {
        let res = viewModel.startScenarioSession(scenarioCode: scenario.code, trackId: nil)
        if let ok = res as? CoreResultSuccess<ScenarioSession> {
            activeScenarioCode = scenario.code
            activeScenarioSessionId = ok.value?.id
            statusNotice = "Đã mở tình huống '\(scenario.titleVi)'."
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

    func clearChat() {
        backendHandle.resetFollowUpSessions()
        chatTurns = []
        streamedSegments = []
        completedResponse = nil
        candidates = []
        lastAskedQuestion = nil
        statusNotice = nil
    }

    func streamAsk(
        questionText: String,
        usePhoto: Bool = true,
        photoUriOverride: String? = nil,
        photoLabel: String? = nil,
        audioUri: String? = nil,
        recordChatTurn: Bool = false
    ) {
        let cleaned = questionText.trimmingCharacters(in: .whitespacesAndNewlines)
        Task {
            isStreaming = true
            streamedSegments = []
            completedResponse = nil
            candidates = []
            lastAskedQuestion = cleaned
            statusNotice = nil
            tts.missingVoiceWarnings = []

            let resolvedPhoto = (activeScenarioSessionId == nil && usePhoto) ? (photoUriOverride ?? selectedPhotoUri) : nil
            let flow = viewModel.streamAsk(
                questionText: cleaned,
                audioUri: audioUri,
                photoUri: resolvedPhoto,
                scenarioId: activeScenarioSessionId,
                trackId: nil,
                processingMode: uiState.processingMode,
                isOffline: false
            )

            var finalSegments: [ResponseSegment] = []
            var finalResponse: Response? = nil
            var finalCandidates: [CardCandidate] = []

            for await event in flow {
                switch onEnum(of: event) {
                case .segment(let segEvent):
                    finalSegments.append(segEvent.segment)
                    streamedSegments = finalSegments
                    if tts.autoPlay {
                        tts.speak(text: segEvent.segment.text, language: segEvent.segment.lang)
                    }
                case .responseCompleted(let respEvent):
                    finalResponse = respEvent.response
                    completedResponse = respEvent.response
                case .cardCandidatesReady(let candEvent):
                    finalCandidates = candEvent.candidates
                    candidates = candEvent.candidates
                case .completed(let doneEvent):
                    finalResponse = doneEvent.outcome.response
                    finalCandidates = doneEvent.outcome.cardCandidates
                    if finalSegments.isEmpty {
                        finalSegments = doneEvent.outcome.response.segments
                        streamedSegments = finalSegments
                    }
                    completedResponse = finalResponse
                    candidates = finalCandidates
                case .queued:
                    statusNotice = "Đang ngoại tuyến — câu hỏi sẽ tự gửi khi có mạng."
                case .failed(let failEvent):
                    statusNotice = CoreErrorFormatter.shared.formatVi(error: failEvent.error)
                }
            }

            if recordChatTurn {
                chatTurns.append(
                    AskChatTurnItem(
                        id: nextChatTurnId,
                        question: cleaned,
                        photoLabel: resolvedPhoto != nil ? photoLabel : nil,
                        segments: finalSegments,
                        response: finalResponse,
                        candidates: finalCandidates
                    )
                )
                nextChatTurnId += 1
            }

            isStreaming = false
        }
    }

    func saveCandidate(_ candidate: CardCandidate, photoUriOverride: String? = nil) {
        let result = viewModel.saveCardCandidate(
            candidate: candidate,
            photoUri: photoUriOverride ?? selectedPhotoUri,
            tripId: nil,
            origin: CardOrigin.ai,
            sourceSender: nil,
            resolution: DuplicateResolutionPromptOnSenseMismatch.shared
        )
        if result is CoreResultSuccess<SaveCardOutcome> {
            statusNotice = "Đã lưu thẻ '\(candidate.term)'."
        }
    }

    // MARK: - M9 XR Language Teacher Alignment (Persona, E2B/E4B, Benchmark, Arcade)

    func setPersona(_ persona: Persona) {
        viewModel.setPersona(persona: persona)
    }

    func selectActiveCorePack(packId: String) {
        let res = viewModel.selectActiveCorePack(packId: packId)
        if res is CoreResultSuccess<Learner> {
            statusNotice = "Đã chuyển mô hình lõi đang hoạt động."
        } else if let fail = res as? CoreResultFailure {
            statusNotice = CoreErrorFormatter.shared.formatVi(error: fail.error)
        }
    }

    func runModelBenchmark(packId: String) async -> OfflineBenchmarkMetrics? {
        if let metrics = await liteRtAdapter.runBenchmark(packId: packId) {
            _ = viewModel.recordOfflineBenchmark(metrics: metrics)
            let caps = deviceProbe.probe()
            let updatedCaps = DeviceCapabilities(
                os: caps.os,
                totalRamMb: caps.totalRamMb,
                availableMemoryMb: caps.availableMemoryMb,
                freeStorageMb: caps.freeStorageMb,
                hasNpuOrNeuralEngine: caps.hasNpuOrNeuralEngine,
                osMajorVersion: caps.osMajorVersion,
                benchmarkLatencyMs: KotlinLong(value: metrics.ttftMs)
            )
            _ = viewModel.assessDevice(
                capabilities: updatedCaps,
                thresholds: DeviceTierThresholds.companion.DEFAULT
            )
            statusNotice = "Đã đo xong hiệu năng mô hình ngoại tuyến."
            return metrics
        }
        statusNotice = "Cần chạy trên thiết bị thật đã cài gói mô hình để đo Benchmark."
        return nil
    }

    func startArcadeBlitzRound(maxQuestions: Int32 = 16) -> MinigameRound {
        viewModel.startArcadeBlitzRound(maxQuestions: maxQuestions)
    }

    func recordArcadeBlitzScore(_ score: Int32) {
        _ = viewModel.recordArcadeBlitzScore(score: score)
    }

    func freeStorageBytes() -> Int64 {
        let homeUrl = URL(fileURLWithPath: NSHomeDirectory())
        let values = try? homeUrl.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        return values?.volumeAvailableCapacityForImportantUsage ?? 0
    }

    // MARK: - M4 Direct Moments, Symmetric Circle & Safety (EPIC-07)

    private func syncWidgetCache(_ snapshot: WidgetMomentSnapshot?) {
        guard let snap = snapshot else {
            WordwayMomentWidgetStore.save(nil)
            return
        }
        WordwayMomentWidgetStore.save(
            WordwayWidgetMomentPayload(
                momentId: snap.momentId,
                senderDisplayName: snap.senderDisplayName,
                term: snap.term,
                sense: snap.sense,
                phonetic: snap.phonetic,
                targetLanguageIso: snap.targetLanguage.isoCode,
                deepLinkUri: snap.deepLinkUri
            )
        )
    }

    func createMomentsAccount(
        provider: MomentAuthProvider,
        providerToken: String,
        displayName: String,
        dateOfBirth: String,
        ageAttested16Plus: Bool
    ) {
        Task {
            let res = try? await viewModel.createMomentsAccount(
                provider: provider,
                providerToken: providerToken,
                displayName: displayName,
                dateOfBirth: dateOfBirth,
                ageAttested16Plus: ageAttested16Plus
            )
            if let ok = res as? CoreResultSuccess<MomentsAccountState>, let value = ok.value {
                statusNotice = "Đã mở Wordway Moments cho \(value.displayName ?? displayName)."
            } else {
                statusNotice = "Không thể kích hoạt Moments — kiểm tra điều kiện 16+."
            }
        }
    }

    func createFriendInvite() {
        Task {
            let res = try? await viewModel.createFriendInvite()
            if let ok = res as? CoreResultSuccess<FriendInvite>, let invite = ok.value {
                latestInviteCode = invite.inviteCode
                statusNotice = "Mã mời Circle: \(invite.inviteCode)"
            } else if let fail = res as? CoreResultFailure {
                statusNotice = CoreErrorFormatter.shared.formatVi(error: fail.error)
            }
        }
    }

    func acceptFriendInvite(code: String) {
        Task {
            let res = try? await viewModel.acceptFriendInvite(inviteCode: code)
            if let ok = res as? CoreResultSuccess<CircleFriend>, let friend = ok.value {
                _ = try? await viewModel.refreshMomentsInbox()
                statusNotice = "Đã kết bạn 2 chiều với \(friend.displayName)."
            } else if let fail = res as? CoreResultFailure {
                statusNotice = CoreErrorFormatter.shared.formatVi(error: fail.error)
            }
        }
    }

    func removeCircleFriend(accountId: String) {
        Task {
            _ = try? await viewModel.removeCircleFriend(friendAccountId: accountId)
            statusNotice = "Đã hủy kết bạn 2 chiều."
        }
    }

    func refreshMoments() {
        Task {
            _ = try? await viewModel.refreshMomentsInbox()
            let sentRes = try? await viewModel.listSentMoments()
            if let ok = sentRes as? CoreResultSuccess<NSArray>, let items = ok.value as? [SentMomentItem] {
                sentMoments = items
            }
            statusNotice = "Đã đồng bộ hộp thư & widget Moments."
        }
    }

    func evaluateCardPronunciation(
        cardId: String,
        audioUri: String
    ) async -> PronunciationFeedback? {
        let res = try? await viewModel.evaluateCardPronunciation(
            cardId: cardId,
            audioUri: audioUri,
            saveAudioForReplay: false,
            processingMode: uiState.processingMode
        )
        if let ok = res as? CoreResultSuccess<PronunciationFeedback> {
            return ok.value
        }
        return nil
    }

    func sendDirectMoment(
        cardId: String,
        recipientIds: [String],
        ttl: DirectMomentTtl,
        applyBlur: Bool
    ) {
        Task {
            isProcessingPrivacyBlur = true
            let sourceCard = viewModel.card(cardId: cardId)
            let blurResult = await IosPrivacyBlurProcessor.prepareSquareMomentPhoto(
                sourceUriString: sourceCard?.coverPhoto?.uri,
                fallbackCardId: cardId,
                applyPrivacyBlur: applyBlur
            )
            isProcessingPrivacyBlur = false
            if blurResult.usedDemoFallback {
                statusNotice = "Không tìm thấy ảnh gốc trên máy để xử lý bảo mật. Hãy chọn thẻ có ảnh chụp thật."
                return
            }
            let res = try? await viewModel.sendDirectMoment(
                cardId: cardId,
                photo: blurResult.payload,
                recipientAccountIds: recipientIds,
                ttl: ttl,
                isOffline: false
            )
            if res is CoreResultSuccess<SendMomentOutcome> {
                let blurNote = (applyBlur && blurResult.totalRegionsBlurred > 0)
                    ? " (đã làm mờ \(blurResult.facesDetected) khuôn mặt, \(blurResult.platesDetected) biển số)"
                    : ""
                statusNotice = "Đã gửi thẻ tới bạn thân\(blurNote)."
                refreshMoments()
            }
        }
    }

    func retryPendingMoments() {
        Task {
            _ = try? await viewModel.retryPendingMoments()
            statusNotice = "Đã thử gửi lại các Moment đang chờ."
        }
    }

    func saveReceivedMoment(momentId: String, createMissingTrack: Bool = false) {
        Task {
            let res = try? await viewModel.saveReceivedMomentAsCard(
                momentId: momentId,
                createMissingTrack: createMissingTrack,
                defaultLevelForNewTrack: Level.a1,
                resolution: DuplicateResolutionPromptOnSenseMismatch.shared
            )
            if let ok = res as? CoreResultSuccess<SaveMomentOutcome>, let outcome = ok.value {
                if let saved = outcome as? SaveMomentOutcomeSaved {
                    statusNotice = "Đã lưu thẻ độc lập '\(saved.card.term)'."
                    missingTrackMomentId = nil
                    missingTrackLanguage = nil
                } else if let required = outcome as? SaveMomentOutcomeTrackRequired {
                    missingTrackMomentId = required.momentId
                    missingTrackLanguage = required.targetLanguage
                }
            }
        }
    }

    func reportMoment(momentId: String) {
        Task {
            _ = try? await viewModel.reportMoment(
                momentId: momentId,
                reason: MomentReportReason.nonLearningContent,
                details: nil
            )
            statusNotice = "Đã gửi báo cáo tới hàng đợi MODERATOR."
        }
    }

    func blockSender(accountId: String, displayName: String) {
        Task {
            let res = try? await viewModel.blockSender(
                senderAccountId: accountId,
                senderDisplayName: displayName
            )
            if let ok = res as? CoreResultSuccess<BlockSenderOutcome>, let out = ok.value {
                statusNotice = "Đã chặn \(displayName), gỡ widget và ẩn danh \(out.savedCardsAnonymized) thẻ đã lưu."
            }
        }
    }

    func withdrawMoment(momentId: String) {
        Task {
            _ = try? await viewModel.withdrawMoment(momentId: momentId)
            statusNotice = "Đã thu hồi Moment (ảnh sẽ xóa cứng trong 24h)."
            refreshMoments()
        }
    }

    func deleteMomentsAccount() {
        Task {
            _ = try? await viewModel.deleteMomentsAccount()
            sentMoments = []
            statusNotice = "Đã xóa hồ sơ Moments. Thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
        }
    }

    // MARK: - M5 Discover & PublicMoments (EPIC-08)

    func setDiscoverEnabled(_ enabled: Bool) {
        Task {
            let res = try? await viewModel.setDiscoverEnabled(enabled: enabled)
            if let ok = res as? CoreResultSuccess<KotlinBoolean>, ok.value?.boolValue == true {
                _ = try? await viewModel.refreshDiscoverFeed(cursor: nil, limit: 50)
                statusNotice = "Đã bật Discover và xếp hạng cục bộ trên thiết bị."
            } else if let fail = res as? CoreResultFailure {
                statusNotice = CoreErrorFormatter.shared.formatVi(error: fail.error)
            } else if !enabled {
                statusNotice = "Đã tắt Discover."
            }
        }
    }

    func refreshDiscoverFeed() {
        Task {
            _ = try? await viewModel.refreshDiscoverFeed(cursor: nil, limit: 50)
            statusNotice = "Đã tải lô Discover (tối đa 50 thẻ) và xếp hạng cục bộ."
        }
    }

    func publishPublicMoment(cardId: String) {
        Task {
            isProcessingPrivacyBlur = true
            let sourceCard = viewModel.card(cardId: cardId)
            let blurResult = await IosPrivacyBlurProcessor.prepareSquareMomentPhoto(
                sourceUriString: sourceCard?.coverPhoto?.uri,
                fallbackCardId: cardId,
                applyPrivacyBlur: true
            )
            isProcessingPrivacyBlur = false
            if blurResult.usedDemoFallback {
                statusNotice = "Không tìm thấy ảnh gốc trên máy để xử lý bảo mật. Hãy chọn thẻ có ảnh chụp thật."
                return
            }
            let res = try? await viewModel.publishPublicMoment(cardId: cardId, photo: blurResult.payload)
            if let ok = res as? CoreResultSuccess<CachedMoment>, let moment = ok.value {
                let blurNote = blurResult.totalRegionsBlurred > 0
                    ? " (đã làm mờ \(blurResult.facesDetected) khuôn mặt, \(blurResult.platesDetected) biển số)"
                    : ""
                if moment.moderationStatus == MomentModerationStatus.approved {
                    statusNotice = "Đã đăng thẻ lên Discover\(blurNote)."
                } else if moment.moderationStatus == MomentModerationStatus.pending {
                    statusNotice = "Thẻ đang chờ kiểm duyệt tự động\(blurNote)."
                } else {
                    statusNotice = "Chưa được duyệt: \(moment.rejectionReason ?? "")"
                }
                refreshMoments()
            } else {
                statusNotice = "Thẻ tự tạo chỉ lưu riêng tư, chưa hỗ trợ đăng lên Discover."
            }
        }
    }

    func saveDiscoverMoment(momentId: String) {
        Task {
            let res = try? await viewModel.saveDiscoverMomentAsCard(
                momentId: momentId,
                resolution: DuplicateResolutionPromptOnSenseMismatch.shared
            )
            if let ok = res as? CoreResultSuccess<SaveDiscoverMomentOutcome>, let out = ok.value {
                if let saved = out as? SaveDiscoverMomentOutcomeSaved {
                    statusNotice = "Đã lưu thẻ '\(saved.card.term)' từ Discover."
                } else if let gone = out as? SaveDiscoverMomentOutcomeMomentGone {
                    statusNotice = gone.noticeVi
                } else {
                    statusNotice = "Thẻ đã có trong Bộ sưu tập."
                }
            }
        }
    }

    func reportDiscoverMoment(momentId: String) {
        Task {
            _ = try? await viewModel.reportDiscoverMoment(
                momentId: momentId,
                reason: MomentReportReason.nonLearningContent,
                details: nil
            )
            statusNotice = "Đã báo cáo và ẩn Moment khỏi Discover."
        }
    }

    func markDiscoverSeen(momentId: String) {
        viewModel.markDiscoverMomentSeen(momentId: momentId, reason: SeenMomentReason.viewed)
    }
}
