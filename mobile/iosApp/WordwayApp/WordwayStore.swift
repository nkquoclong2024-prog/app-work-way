import Foundation
import Observation
import SwiftUI
import WordwayShared

/// Thin SwiftUI state bridge subscribing to KMP `WordwayCore`'s 5 domain slice `StateFlow`s via SKIE (ADR-0001).
@MainActor
@Observable
final class WordwayStore {
    let core: WordwayCore
    let endpointConfig: WordwayEndpointConfig
    private let backendHandle: WordwayIosBackendHandle
    private let httpTransport: IosHttpTransport
    private let attestationProvider: IosDeviceCheckAttestationProvider
    private let liteRtAdapter: IosLiteRtInferenceAdapter
    private let cutoutAdapter = IosObjectCutoutAdapter()
    private let connectivityAdapter = IosConnectivityAdapter()
    let tts = IosTextToSpeechAdapter()
    let cameraController = IosCameraController()
    let audioRecorder = IosAudioRecorderAdapter()
    let speechRecognizer = IosSpeechRecognizerAdapter()
    let modelPackDownloader: IosModelPackDownloader
    private let deviceProbe = IosDeviceCapabilityProbe()

    @ObservationIgnored private var learnerStateTask: Task<Void, Never>?
    @ObservationIgnored private var askStateTask: Task<Void, Never>?
    @ObservationIgnored private var cardsStateTask: Task<Void, Never>?
    @ObservationIgnored private var modelPacksStateTask: Task<Void, Never>?
    @ObservationIgnored private var momentsStateTask: Task<Void, Never>?

    var learnerState: LearnerSlice
    var askState: AskSessionState
    var cardsState: CardsSlice
    var modelPacksState: ModelPacksSlice
    var momentsState: MomentsSlice
    var selectedPhotoUri: String? = nil
    var statusNotice: String?
    var lastErrorMessage: String?
    var isProcessingPrivacyBlur: Bool = false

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
        weak var resolvedCoreRef: WordwayCore? = nil
        let inferenceAdapter = IosLiteRtInferenceAdapter(
            modelFileProvider: {
                let descriptor = resolvedCoreRef?.modelPacks.activeCoreDescriptor()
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
            objectCutoutBridge: cutoutAdapter,
            textToSpeechBridge: tts,
            connectivityBridge: connectivityAdapter,
            allowDemoFallback: false,
            allowDemoMomentsFallback: allowDemoMomentsFallback,
            localPhotoBytesLoader: { uri in
                IosHttpTransport.readLocalUriKotlinByteArray(uriString: uri)
            }
        )
        let core = handle.core
        resolvedCoreRef = core
        self.endpointConfig = handle.endpointConfig
        self.backendHandle = handle
        self.httpTransport = transport
        self.attestationProvider = attestation
        self.liteRtAdapter = inferenceAdapter
        self.modelPackDownloader = downloader
        self.core = core

        self.learnerState = core.learner.state.value
        self.askState = core.ask.state.value
        self.cardsState = core.cards.state.value
        self.modelPacksState = core.modelPacks.state.value
        self.momentsState = core.moments.state.value

        let diskState = downloader.scanDiskState(descriptors: ModelPackCatalog.shared.entries)
        core.modelPacks.reconcileStorage(
            installedPackIdsOnDisk: diskState.installedIds,
            partialBytesByPackId: diskState.partialBytes
        )

        if core.learner.state.value.activeTrack == nil {
            _ = core.learner.createTrack(
                targetLanguage: TargetLanguageCode.en,
                level: Level.a2,
                dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                activate: true
            )
        }
        _ = core.learner.assessDevice(
            capabilities: deviceProbe.probe(),
            thresholds: DeviceTierThresholds.companion.DEFAULT
        )

        self.learnerState = core.learner.state.value
        self.askState = core.ask.state.value
        self.cardsState = core.cards.state.value
        self.modelPacksState = core.modelPacks.state.value
        self.momentsState = core.moments.state.value
        self.syncWidgetCache(core.moments.state.value.latestWidgetMoment)

        learnerStateTask = Task { [weak self] in
            for await nextState in core.learner.state {
                guard let self else { break }
                self.learnerState = nextState
            }
        }
        askStateTask = Task { [weak self] in
            for await nextAsk in core.ask.state {
                guard let self else { break }
                self.askState = nextAsk
            }
        }
        cardsStateTask = Task { [weak self] in
            for await nextCards in core.cards.state {
                guard let self else { break }
                self.cardsState = nextCards
            }
        }
        modelPacksStateTask = Task { [weak self] in
            for await nextPacks in core.modelPacks.state {
                guard let self else { break }
                self.modelPacksState = nextPacks
            }
        }
        momentsStateTask = Task { [weak self] in
            for await nextMoments in core.moments.state {
                guard let self else { break }
                self.momentsState = nextMoments
                self.syncWidgetCache(nextMoments.latestWidgetMoment)
            }
        }
    }

    deinit {
        modelPackDownloader.cancelAll()
        liteRtAdapter.close()
        learnerStateTask?.cancel()
        askStateTask?.cancel()
        cardsStateTask?.cancel()
        modelPacksStateTask?.cancel()
        momentsStateTask?.cancel()
        core.close()
    }

    func dismissError() {
        lastErrorMessage = nil
    }

    func drainQueuedAsks() {
        Task {
            _ = try? await core.ask.drainQueuedAsks()
        }
    }

    func setPersona(_ persona: Persona) {
        _ = core.learner.setPersona(persona: persona)
    }

    func selectActiveCorePack(packId: String) {
        switch onEnum(of: core.modelPacks.selectActiveCorePack(packId: packId)) {
        case .activated:
            statusNotice = "Đã chuyển gói AI đang dùng."
        case .failed(let failed):
            statusNotice = failed.messageVi
        }
    }

    func runModelBenchmark(packId: String) async -> OfflineBenchmarkMetrics? {
        if let metrics = await liteRtAdapter.runBenchmark(packId: packId) {
            _ = core.learner.recordOfflineBenchmark(metrics: metrics)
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
            _ = core.learner.assessDevice(
                capabilities: updatedCaps,
                thresholds: DeviceTierThresholds.companion.DEFAULT
            )
            statusNotice = "Đã đo xong hiệu năng ngoại tuyến."
            return metrics
        }
        statusNotice = "Cần chạy trên thiết bị thật đã cài gói AI để kiểm tra hiệu năng."
        return nil
    }

    func startArcadeBlitzRound(maxQuestions: Int32 = 16) -> MinigameRound {
        core.cards.startArcadeBlitzRound(maxQuestions: maxQuestions)
    }

    func recordArcadeBlitzScore(_ score: Int32) {
        switch onEnum(of: core.cards.recordArcadeBlitzScore(score: score)) {
        case .recorded:
            break
        case .failed(let failed):
            lastErrorMessage = failed.messageVi
        }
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
            do {
                let outcome = try await core.moments.createAccount(
                    provider: provider,
                    providerToken: providerToken,
                    displayName: displayName,
                    dateOfBirth: dateOfBirth,
                    ageAttested16Plus: ageAttested16Plus
                )
                switch onEnum(of: outcome) {
                case .connected(let connected):
                    statusNotice = "Đã mở Moments cho \(connected.account.displayName ?? displayName)."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể bật Moments. Vui lòng kiểm tra thông tin và thử lại."
            }
        }
    }

    func createFriendInvite() {
        Task {
            do {
                let outcome = try await core.moments.createFriendInvite()
                switch onEnum(of: outcome) {
                case .created(let created):
                    statusNotice = "Mã mời của bạn: \(created.invite.inviteCode)"
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không tạo được mã mời. Vui lòng thử lại."
            }
        }
    }

    func acceptFriendInvite(code: String) {
        Task {
            do {
                let outcome = try await core.moments.acceptFriendInvite(inviteCode: code)
                switch onEnum(of: outcome) {
                case .added(let added):
                    _ = try? await core.moments.refreshInbox()
                    statusNotice = "Đã kết bạn với \(added.friend.displayName)."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể chấp nhận mã mời. Vui lòng thử lại."
            }
        }
    }

    func removeCircleFriend(accountId: String) {
        Task {
            do {
                let outcome = try await core.moments.removeCircleFriend(friendAccountId: accountId)
                switch onEnum(of: outcome) {
                case .succeeded:
                    statusNotice = "Đã hủy kết bạn."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể hủy kết bạn lúc này."
            }
        }
    }

    func refreshMoments() {
        Task {
            do {
                let inboxOutcome = try await core.moments.refreshInbox()
                _ = try? await core.moments.listSentMoments()
                switch onEnum(of: inboxOutcome) {
                case .loaded:
                    statusNotice = "Đã đồng bộ khoảnh khắc mới nhất."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể đồng bộ lúc này. Vui lòng thử lại."
            }
        }
    }

    func evaluateCardPronunciation(
        cardId: String,
        audioUri: String
    ) async -> PronunciationFeedback? {
        do {
            let outcome = try await core.cards.evaluateCardPronunciation(
                cardId: cardId,
                audioUri: audioUri,
                saveAudioForReplay: false,
                processingMode: learnerState.processingMode
            )
            switch onEnum(of: outcome) {
            case .evaluated(let evaluated):
                return evaluated.feedback
            case .failed(let failed):
                statusNotice = failed.messageVi
                return nil
            }
        } catch {
            return nil
        }
    }

    func sendDirectMoment(
        cardId: String,
        recipientIds: [String],
        ttl: DirectMomentTtl,
        applyBlur: Bool
    ) {
        Task {
            isProcessingPrivacyBlur = true
            let sourceCard = core.cards.card(cardId: cardId)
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
            do {
                let outcome = try await core.moments.sendDirectMoment(
                    cardId: cardId,
                    photo: blurResult.payload,
                    recipientAccountIds: recipientIds,
                    ttl: ttl,
                    isOffline: false
                )
                let blurNote = (applyBlur && blurResult.totalRegionsBlurred > 0)
                    ? " (đã làm mờ \(blurResult.facesDetected) khuôn mặt, \(blurResult.platesDetected) biển số)"
                    : ""
                switch onEnum(of: outcome) {
                case .sent:
                    statusNotice = "Đã gửi thẻ tới bạn thân\(blurNote)."
                    refreshMoments()
                case .queuedOffline:
                    statusNotice = "Đang ngoại tuyến. Thẻ sẽ tự gửi khi có mạng."
                    refreshMoments()
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể gửi thẻ lúc này. Vui lòng thử lại."
            }
        }
    }

    func retryPendingMoments() {
        Task {
            do {
                let outcome = try await core.moments.retryPendingMoments()
                switch onEnum(of: outcome) {
                case .drained(let drained):
                    statusNotice = "Đã gửi lại \(drained.result.sentCount) thẻ."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể gửi lại lúc này. Vui lòng kiểm tra mạng."
            }
        }
    }

    func saveReceivedMoment(momentId: String, createMissingTrack: Bool = false) {
        Task {
            do {
                let outcome = try await core.moments.saveReceivedMomentAsCard(
                    momentId: momentId,
                    createMissingTrack: createMissingTrack,
                    defaultLevelForNewTrack: Level.a1,
                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                )
                switch onEnum(of: outcome) {
                case .saved(let saved):
                    statusNotice = "Đã lưu thẻ '\(saved.card.term)'."
                case .duplicateFound:
                    statusNotice = "Thẻ đã có trong Bộ sưu tập."
                case .trackRequired:
                    break
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể lưu thẻ lúc này."
            }
        }
    }

    func reportMoment(momentId: String) {
        Task {
            do {
                let outcome = try await core.moments.reportMoment(
                    momentId: momentId,
                    reason: MomentReportReason.nonLearningContent,
                    details: nil
                )
                switch onEnum(of: outcome) {
                case .reported:
                    statusNotice = "Đã gửi báo cáo."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không gửi được báo cáo lúc này."
            }
        }
    }

    func blockSender(accountId: String, displayName: String) {
        Task {
            do {
                let outcome = try await core.moments.blockSender(
                    senderAccountId: accountId,
                    senderDisplayName: displayName
                )
                switch onEnum(of: outcome) {
                case .blocked(let blocked):
                    statusNotice = "Đã chặn \(displayName) và ẩn danh \(blocked.outcome.savedCardsAnonymized) thẻ đã lưu."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể chặn lúc này."
            }
        }
    }

    func withdrawMoment(momentId: String) {
        Task {
            do {
                let outcome = try await core.moments.withdrawMoment(momentId: momentId)
                switch onEnum(of: outcome) {
                case .succeeded:
                    statusNotice = "Đã thu hồi thẻ đã gửi."
                    refreshMoments()
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể thu hồi thẻ lúc này."
            }
        }
    }

    func deleteMomentsAccount() {
        Task {
            do {
                let outcome = try await core.moments.deleteAccount()
                switch onEnum(of: outcome) {
                case .deleted:
                    statusNotice = "Đã xóa hồ sơ Moments. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể xóa hồ sơ lúc này."
            }
        }
    }

    func setDiscoverEnabled(_ enabled: Bool) {
        Task {
            do {
                let outcome = try await core.moments.setDiscoverEnabled(enabled: enabled)
                switch onEnum(of: outcome) {
                case .updated(let updated):
                    if updated.enabled {
                        do {
                            let feedOutcome = try await core.moments.refreshDiscoverFeed(cursor: nil, limit: 50)
                            switch onEnum(of: feedOutcome) {
                            case .loaded(let loaded):
                                statusNotice = "Đã bật Khám phá (\(loaded.feedState.items.count) thẻ)."
                            case .failed(let failed):
                                statusNotice = failed.messageVi
                            }
                        } catch {
                            statusNotice = "Đã bật Khám phá cộng đồng."
                        }
                    } else {
                        statusNotice = "Đã tắt Khám phá cộng đồng."
                    }
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể cập nhật Khám phá lúc này."
            }
        }
    }

    func refreshDiscoverFeed() {
        Task {
            do {
                let outcome = try await core.moments.refreshDiscoverFeed(cursor: nil, limit: 50)
                switch onEnum(of: outcome) {
                case .loaded(let loaded):
                    statusNotice = "Đã tải \(loaded.feedState.items.count) thẻ mới."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể tải thẻ mới lúc này."
            }
        }
    }

    func publishPublicMoment(cardId: String) {
        Task {
            isProcessingPrivacyBlur = true
            let sourceCard = core.cards.card(cardId: cardId)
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
            do {
                let outcome = try await core.moments.publishPublicMoment(cardId: cardId, photo: blurResult.payload)
                switch onEnum(of: outcome) {
                case .published(let published):
                    let moment = published.moment
                    let blurNote = blurResult.totalRegionsBlurred > 0
                        ? " (đã làm mờ \(blurResult.facesDetected) khuôn mặt, \(blurResult.platesDetected) biển số)"
                        : ""
                    if moment.moderationStatus == MomentModerationStatus.approved {
                        statusNotice = "Đã đăng thẻ lên Khám phá\(blurNote)."
                    } else if moment.moderationStatus == MomentModerationStatus.pending {
                        statusNotice = "Thẻ đang chờ kiểm duyệt tự động\(blurNote)."
                    } else {
                        statusNotice = "Chưa được duyệt: \(moment.rejectionReason ?? "")"
                    }
                    refreshMoments()
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Chỉ thẻ chụp từ Camera mới đăng được lên Khám phá."
            }
        }
    }

    func saveDiscoverMoment(momentId: String) {
        Task {
            do {
                let outcome = try await core.moments.saveDiscoverMomentAsCard(
                    momentId: momentId,
                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                )
                switch onEnum(of: outcome) {
                case .saved(let saved):
                    statusNotice = "Đã lưu thẻ '\(saved.card.term)'."
                case .momentGone(let gone):
                    statusNotice = gone.noticeVi
                case .duplicateFound:
                    statusNotice = "Thẻ đã có trong Bộ sưu tập."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể lưu thẻ lúc này."
            }
        }
    }

    func reportDiscoverMoment(momentId: String) {
        Task {
            do {
                let outcome = try await core.moments.reportDiscoverMoment(
                    momentId: momentId,
                    reason: MomentReportReason.nonLearningContent,
                    details: nil
                )
                switch onEnum(of: outcome) {
                case .reported:
                    statusNotice = "Đã báo cáo và ẩn thẻ khỏi Khám phá."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không gửi được báo cáo lúc này."
            }
        }
    }

    func markDiscoverSeen(momentId: String) {
        core.moments.markDiscoverMomentSeen(momentId: momentId, reason: SeenMomentReason.viewed)
    }
}
