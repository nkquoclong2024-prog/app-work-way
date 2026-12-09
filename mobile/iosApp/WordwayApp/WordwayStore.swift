import AVFoundation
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
    let googleIosClientId: String?
    private let backendHandle: WordwayIosBackendHandle
    private let httpTransport: IosHttpTransport
    private let attestationProvider: IosDeviceCheckAttestationProvider
    private let secureTokenStorageBridge: IosKeychainSecureTokenBridge
    private let appleSignInAdapter = IosAppleSignInAdapter()
    private let googleSignInAdapter = IosGoogleSignInAdapter()
    private let nativeLiteRtRuntimeAdapter: IosNativeLiteRtRuntimeAdapter
    private let imageResizerAdapter: IosImageResizerAdapter
    private let inferencePort: LiteRtOnDeviceInferencePort?
    private let cutoutAdapter = IosObjectCutoutAdapter()
    private let connectivityAdapter = IosConnectivityAdapter()
    private let modelPackTransferAdapter: IosModelPackTransferAdapter
    private let modelPackStorageAdapter: IosModelPackStorageAdapter
    private let soundEffectsAdapter: IosSoundEffectsBridgeAdapter
    private let speechRecognizerBridgeAdapter: IosSpeechRecognizerBridgeAdapter
    private let neuralTtsBridgeAdapter: IosNeuralTtsBridgeAdapter
    private let neuralAsrBridgeAdapter: IosNeuralAsrBridgeAdapter
    let tts = IosTextToSpeechAdapter()
    let cameraController = IosCameraController()
    let audioRecorder = IosAudioRecorderAdapter()
    let speechRecognizer: IosSpeechRecognizerAdapter
    private let deviceProbe: IosDeviceCapabilityProbe

    @ObservationIgnored private var learnerStateTask: Task<Void, Never>?
    @ObservationIgnored private var askStateTask: Task<Void, Never>?
    @ObservationIgnored private var cardsStateTask: Task<Void, Never>?
    @ObservationIgnored private var modelPacksStateTask: Task<Void, Never>?
    @ObservationIgnored private var momentsStateTask: Task<Void, Never>?
    @ObservationIgnored private var ttsEngineTask: Task<Void, Never>?
    @ObservationIgnored private var ttsFallbackTask: Task<Void, Never>?
    @ObservationIgnored private var asrEngineTask: Task<Void, Never>?
    @ObservationIgnored private var asrFallbackTask: Task<Void, Never>?
    @ObservationIgnored private var startupReconcileTask: Task<Void, Never>?

    var learnerState: LearnerSlice
    var askState: AskSessionState
    var cardsState: CardsSlice
    var modelPacksState: ModelPacksUiState
    var momentsState: MomentsSlice
    var lastTtsEngineUsed: String?
    var lastOnnxTtsFallbackReason: String?
    var lastAsrEngineUsed: String?
    var lastOnnxAsrFallbackReason: String?
    var selectedPhotoUri: String? = nil
    var statusNotice: String?
    var lastErrorMessage: String?
    var isProcessingPrivacyBlur: Bool = false

    init(
        databaseName: String = "wordway.db",
        endpointConfig: WordwayEndpointConfig = WordwayEndpointConfig.fromBundleAndEnvironment(),
        googleIosClientId: String? = WordwayEndpointConfig.googleIosClientId()
    ) {
        let attestation = IosDeviceCheckAttestationProvider(
            devAttestationSecret: WordwayEndpointConfig.devAttestationSecret()
        )
        let tokenStorageBridge = IosKeychainSecureTokenBridge()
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
        let probe = IosDeviceCapabilityProbe()
        let transferAdapter = IosModelPackTransferAdapter()
        let storageAdapter = IosModelPackStorageAdapter()
        let runtimeAdapter = IosNativeLiteRtRuntimeAdapter()
        let imageResizerAdapter = IosImageResizerAdapter()
        let speechAdapter = IosSpeechRecognizerAdapter()
        let soundBridge = IosSoundEffectsBridgeAdapter()
        weak var coreRef: WordwayCore? = nil
        let connectivity = self.connectivityAdapter
        let speechBridge = IosSpeechRecognizerBridgeAdapter(
            adapter: speechAdapter,
            isOnlineProvider: { !connectivity.isOffline() },
            requireOnDeviceOnlyProvider: {
                (coreRef?.learner.state.value.processingMode ?? ProcessingMode.offline) == ProcessingMode.offline
            }
        )
        let neuralTtsBridge = IosNeuralTtsBridgeAdapter()
        let neuralAsrBridge = IosNeuralAsrBridgeAdapter()
        weak var inferencePortRef: LiteRtOnDeviceInferencePort? = nil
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
            nativeLiteRtRuntimeBridge: runtimeAdapter,
            imageResizerPort: imageResizerAdapter,
            onDeviceInferencePort: nil,
            objectCutoutBridge: cutoutAdapter,
            textToSpeechBridge: tts,
            connectivityBridge: connectivityAdapter,
            modelPackTransferBridge: transferAdapter,
            modelPackStorageBridge: storageAdapter,
            deviceCapabilitiesProvider: { probe.probe() },
            onOfflineCoreInstalled: { _, installedPath in
                let port = inferencePortRef
                Task.detached(priority: .utility) {
                    try? await port?.prewarm(modelPath: installedPath)
                }
            },
            allowDemoFallback: false,
            allowDemoMomentsFallback: allowDemoMomentsFallback,
            localPhotoBytesLoader: { uri in
                IosLocalMediaLoader.loadBytes(uriString: uri)
            },
            onCancelAskStream: { askId in
                transport.cancelAskStream(askId: askId)
            },
            secureTokenStorageBridge: tokenStorageBridge,
            soundEffectsBridge: soundBridge,
            speechRecognizerBridge: speechBridge,
            speechMemoryGate: nil,
            neuralTtsBridge: neuralTtsBridge,
            neuralAsrBridge: neuralAsrBridge,
            preferredTtsPackIdProvider: { coreRef?.learner.current().preferredTtsPackId },
            onTtsFallbackDiagnostic: nil,
            onAsrFallbackDiagnostic: nil
        )
        let core = handle.core
        coreRef = core
        let inferencePort = handle.inferencePort
        inferencePortRef = inferencePort
        self.endpointConfig = handle.endpointConfig
        self.googleIosClientId = googleIosClientId
        self.backendHandle = handle
        self.httpTransport = transport
        self.attestationProvider = attestation
        self.secureTokenStorageBridge = tokenStorageBridge
        self.nativeLiteRtRuntimeAdapter = runtimeAdapter
        self.imageResizerAdapter = imageResizerAdapter
        self.inferencePort = inferencePort
        self.modelPackTransferAdapter = transferAdapter
        self.modelPackStorageAdapter = storageAdapter
        self.soundEffectsAdapter = soundBridge
        self.speechRecognizerBridgeAdapter = speechBridge
        self.neuralTtsBridgeAdapter = neuralTtsBridge
        self.neuralAsrBridgeAdapter = neuralAsrBridge
        self.speechRecognizer = speechAdapter
        self.deviceProbe = probe
        self.core = core

        self.learnerState = core.learner.state.value
        self.askState = core.ask.state.value
        self.cardsState = core.cards.state.value
        self.modelPacksState = core.modelPacks.state.value
        self.momentsState = core.moments.state.value
        self.lastTtsEngineUsed = core.lastTtsEngineUsed.value
        self.lastOnnxTtsFallbackReason = core.lastOnnxTtsFallbackReason.value
        self.lastAsrEngineUsed = core.lastAsrEngineUsed.value
        self.lastOnnxAsrFallbackReason = core.lastOnnxAsrFallbackReason.value

        if core.learner.state.value.learner.onboardingCompleted && core.learner.state.value.activeTrack == nil {
            _ = core.learner.createTrack(
                targetLanguage: TargetLanguageCode.en,
                level: Level.a2,
                dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                activate: true
            )
        }
        _ = core.learner.assessDevice(
            capabilities: probe.probe(
                benchmarkLatencyMs: core.learner.state.value.learner.lastBenchmark.map {
                    KotlinLong(value: $0.ttftMs)
                }
            ),
            thresholds: DeviceTierThresholds.companion.DEFAULT
        )

        self.learnerState = core.learner.state.value
        self.askState = core.ask.state.value
        self.cardsState = core.cards.state.value
        self.modelPacksState = core.modelPacks.state.value
        self.momentsState = core.moments.state.value
        self.lastTtsEngineUsed = core.lastTtsEngineUsed.value
        self.lastOnnxTtsFallbackReason = core.lastOnnxTtsFallbackReason.value
        self.lastAsrEngineUsed = core.lastAsrEngineUsed.value
        self.lastOnnxAsrFallbackReason = core.lastOnnxAsrFallbackReason.value
        self.syncPlatformPreferences(from: core.learner.state.value.learner)
        self.syncWidgetCache(core.moments.state.value.latestWidgetMoment)

        startupReconcileTask = Task.detached(priority: .utility) {
            core.modelPacks.reconcileOnStartup()
            if !Task.isCancelled &&
                core.learner.state.value.processingMode == ProcessingMode.offline &&
                core.modelPacks.isOfflineCoreReady() {
                try? await inferencePort?.prewarmIfReady()
            }
        }

        learnerStateTask = Task { [weak self] in
            for await nextState in core.learner.state {
                guard let self else { break }
                self.learnerState = nextState
                self.syncPlatformPreferences(from: nextState.learner)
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
        ttsEngineTask = Task { [weak self] in
            for await engine in core.lastTtsEngineUsed {
                guard let self else { break }
                self.lastTtsEngineUsed = engine
            }
        }
        ttsFallbackTask = Task { [weak self] in
            for await reason in core.lastOnnxTtsFallbackReason {
                guard let self else { break }
                self.lastOnnxTtsFallbackReason = reason
            }
        }
        asrEngineTask = Task { [weak self] in
            for await engine in core.lastAsrEngineUsed {
                guard let self else { break }
                self.lastAsrEngineUsed = engine
            }
        }
        asrFallbackTask = Task { [weak self] in
            for await reason in core.lastOnnxAsrFallbackReason {
                guard let self else { break }
                self.lastOnnxAsrFallbackReason = reason
            }
        }
    }

    deinit {
        startupReconcileTask?.cancel()
        httpTransport.cancelAllAskStreams()
        soundEffectsAdapter.stopAll()
        neuralTtsBridgeAdapter.evictSessions()
        neuralAsrBridgeAdapter.evictSessions()
        tts.stop()
        cameraController.stopSessionImmediate()
        let cam = cameraController
        let rec = audioRecorder
        let asr = speechRecognizer
        Task { @MainActor in
            cam.stopSession()
            rec.cancelAndRelease()
            asr.cancel()
        }
        inferencePort?.close()
        learnerStateTask?.cancel()
        askStateTask?.cancel()
        cardsStateTask?.cancel()
        modelPacksStateTask?.cancel()
        momentsStateTask?.cancel()
        ttsEngineTask?.cancel()
        ttsFallbackTask?.cancel()
        asrEngineTask?.cancel()
        asrFallbackTask?.cancel()
        core.close()
    }

    private func syncPlatformPreferences(from learner: Learner) {
        WordwayHaptics.isEnabled = learner.hapticsEnabled
        tts.speechRate = AVSpeechUtteranceDefaultSpeechRate * learner.ttsSpeechRate
        tts.autoPlay = learner.ttsAutoPlay
    }

    func dismissError() {
        lastErrorMessage = nil
    }

    func drainQueuedAsks() {
        Task {
            _ = try? await core.ask.drainQueuedAsks()
        }
    }

    @discardableResult
    func completeOnboarding(
        targetLanguage: TargetLanguageCode,
        level: Level,
        persona: Persona,
        dailyGoalMinutes: Int = 10
    ) -> Bool {
        let outcome = core.learner.completeOnboarding(
            targetLanguage: targetLanguage,
            level: level,
            persona: persona,
            dailyGoalMinutes: Int32(dailyGoalMinutes)
        )
        switch onEnum(of: outcome) {
        case .completed:
            return true
        case .failed(let failed):
            lastErrorMessage = failed.messageVi
            return false
        }
    }

    func updateTrackLevel(_ level: Level) {
        guard let activeTrack = learnerState.activeTrack else { return }
        switch onEnum(of: core.learner.updateTrackLevel(trackId: activeTrack.id, level: level)) {
        case .succeeded:
            break
        case .failed(let failed):
            lastErrorMessage = failed.messageVi
        }
    }

    func setDailyGoalMinutes(_ minutes: Int) {
        switch onEnum(of: core.learner.setDailyGoalMinutes(minutes: Int32(minutes))) {
        case .succeeded:
            break
        case .failed(let failed):
            lastErrorMessage = failed.messageVi
        }
    }

    func setAudioPreferences(
        soundEffectsEnabled: Bool,
        backgroundMusicEnabled: Bool,
        hapticsEnabled: Bool
    ) {
        let updated = core.learner.setAudioPreferences(
            soundEffectsEnabled: soundEffectsEnabled,
            backgroundMusicEnabled: backgroundMusicEnabled,
            hapticsEnabled: hapticsEnabled
        )
        syncPlatformPreferences(from: updated)
    }

    func setTtsPreferences(speechRate: Float, autoPlay: Bool) {
        let updated = core.learner.setTtsPreferences(
            speechRate: speechRate,
            autoPlay: autoPlay
        )
        syncPlatformPreferences(from: updated)
    }

    func setHandsFree(_ enabled: Bool) {
        _ = core.learner.setHandsFree(enabled: enabled)
    }

    func withdrawCloudConsent() {
        Task {
            do {
                _ = try await core.learner.withdrawCloudConsent(
                    policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
                )
                statusNotice = "Đã tắt AI đám mây và chuyển sang xử lý ngoại tuyến trên máy."
            } catch {
                lastErrorMessage = "Không thể rút lại đồng ý AI đám mây lúc này. Vui lòng thử lại."
            }
        }
    }

    func playSoundEffect(_ cue: SoundCue) {
        core.playSoundEffect(cue: cue)
    }

    func playCorrectStreakSound(consecutiveCorrect: Int) {
        core.playCorrectStreakSound(consecutiveCorrect: Int32(consecutiveCorrect))
    }

    func setBackgroundMusicActive(_ active: Bool) {
        core.setBackgroundMusicActive(active: active)
    }

    func setAppForeground(_ inForeground: Bool) {
        core.setAppForeground(inForeground: inForeground)
    }

    func setMicrophoneDucking(_ active: Bool) {
        core.setMicrophoneDucking(active: active)
    }

    func setAskInputStyle(_ style: AskInputStyle) {
        core.ask.setInputStyle(style: style)
    }

    func clearAttachedPhoto() {
        selectedPhotoUri = nil
        core.ask.clearAttachedPhoto()
    }

    var ttsState: TtsPlaybackState {
        askState.ttsState
    }

    func speakText(_ text: String, language: LanguageCode, slow: Bool = false) {
        core.ask.speakText(text: text, language: language, slow: slow)
    }

    func speakTerm(_ term: String, slow: Bool = false) {
        let iso = learnerState.activeTrack?.targetLanguage.isoCode ?? "en"
        let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
        core.ask.speakText(text: term, language: lang, slow: slow)
    }

    func isUtteranceActive(text: String, language: LanguageCode, slow: Bool = false) -> Bool {
        let cleaned = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleaned.isEmpty else { return false }
        let state = askState.ttsState
        guard state.isSpeaking || state.isSynthesizing else { return false }
        let key = TtsOrchestrator.companion.utteranceKey(
            text: cleaned,
            language: language,
            slow: slow
        )
        return state.activeUtteranceKey == key
    }

    func isTermSpeaking(_ term: String, slow: Bool = false) -> Bool {
        let iso = learnerState.activeTrack?.targetLanguage.isoCode ?? "en"
        let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
        return isUtteranceActive(text: term, language: lang, slow: slow)
    }

    func isResponseReplayActive(responseId: String, slow: Bool = false) -> Bool {
        let state = askState.ttsState
        guard state.isSpeaking || state.isSynthesizing else { return false }
        return state.activeUtteranceKey == "response|\(responseId)|\(slow)"
    }

    func isPreviewTtsActive() -> Bool {
        let lang = learnerState.activeTrack?.targetLanguage.languageCode ?? LanguageCode.vi
        let sampleText = WordwayDisplayLabels.shared.ttsSamplePhrase(language: lang)
        return isUtteranceActive(text: sampleText, language: lang, slow: false)
    }

    func previewInstalledTtsPack(packId: String) {
        _ = core.learner.setPreferredTtsPackId(packId: packId)
        let lang = learnerState.activeTrack?.targetLanguage.languageCode ?? LanguageCode.vi
        let sampleText = WordwayDisplayLabels.shared.ttsSamplePhrase(language: lang)
        core.ask.speakText(text: sampleText, language: lang, slow: false)
    }

    func setPersona(_ persona: Persona) {
        _ = core.learner.setPersona(persona: persona)
    }

    func confirmCloudProcessingConsent() {
        _ = core.learner.recordConsent(
            type: ConsentType.cloudProcessing,
            decision: ConsentDecision.granted,
            policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
        )
        switch onEnum(of: core.learner.setProcessingMode(mode: ProcessingMode.cloud)) {
        case .succeeded:
            break
        case .failed(let failed):
            lastErrorMessage = failed.messageVi
        }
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

    // MARK: - Direct Moments, Circle & Safety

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

    func requestMomentsEmailOtp(email: String) async throws -> EmailOtpChallengeOutcome {
        try await core.moments.requestEmailOtp(email: email)
    }

    func authenticateWithApple() async -> IosNativeAuthResult {
        await appleSignInAdapter.signIn()
    }

    func authenticateWithGoogle() async -> IosNativeAuthResult {
        await googleSignInAdapter.signIn(clientId: googleIosClientId)
    }

    func signInWithProvider(
        provider: MomentAuthProvider,
        providerToken: String,
        providerNonce: String? = nil,
        displayName: String? = nil
    ) async throws -> MomentsAccountOutcome {
        let outcome = try await core.moments.signInWithProvider(
            provider: provider,
            providerToken: providerToken,
            providerNonce: providerNonce,
            displayName: displayName
        )
        if case .connected(let connected) = onEnum(of: outcome) {
            let resolvedName = connected.account.displayName ?? displayName ?? "Tài khoản Moments"
            statusNotice = "Đã kết nối Moments (\(resolvedName))."
            refreshMoments()
        }
        return outcome
    }

    func signOutMomentsAccount() async {
        do {
            let outcome = try await core.moments.signOut()
            let updatedSlice = core.moments.state.value
            self.momentsState = updatedSlice
            self.syncWidgetCache(updatedSlice.latestWidgetMoment)
            switch onEnum(of: outcome) {
            case .signedOut(let signedOut):
                statusNotice = signedOut.serverRevoked
                    ? "Đã đăng xuất Moments. Bộ thẻ học và chuỗi ngày trên máy vẫn giữ nguyên."
                    : "Đã đăng xuất Moments trên thiết bị này. Bộ thẻ học và chuỗi ngày vẫn giữ nguyên."
            }
        } catch {
            statusNotice = "Không thể đăng xuất Moments lúc này. Vui lòng thử lại."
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
                    statusNotice = "Đã đồng bộ Moments mới nhất."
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
            let blurResult: IosPrivacyBlurResult
            do {
                defer { isProcessingPrivacyBlur = false }
                blurResult = try await IosPrivacyBlurProcessor.prepareSquareMomentPhoto(
                    sourceUriString: sourceCard?.coverPhoto?.uri,
                    applyPrivacyBlur: applyBlur
                )
            } catch let blurError as IosPrivacyBlurError {
                statusNotice = blurError.userMessageVi
                return
            } catch {
                statusNotice = IosPrivacyBlurError.coreImageBlurFailed.userMessageVi
                return
            }
            do {
                let outcome = try await core.moments.sendDirectMoment(
                    cardId: cardId,
                    photo: blurResult.payload,
                    recipientAccountIds: recipientIds,
                    ttl: ttl,
                    isOffline: connectivityAdapter.isOffline()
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
                    statusNotice = "Đã xóa tài khoản Moments. Bộ thẻ học ngoại tuyến của bạn vẫn giữ nguyên."
                case .failed(let failed):
                    statusNotice = failed.messageVi
                }
            } catch {
                statusNotice = "Không thể xóa tài khoản lúc này."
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
            let blurResult: IosPrivacyBlurResult
            do {
                defer { isProcessingPrivacyBlur = false }
                blurResult = try await IosPrivacyBlurProcessor.prepareSquareMomentPhoto(
                    sourceUriString: sourceCard?.coverPhoto?.uri,
                    applyPrivacyBlur: true
                )
            } catch let blurError as IosPrivacyBlurError {
                statusNotice = blurError.userMessageVi
                return
            } catch {
                statusNotice = IosPrivacyBlurError.coreImageBlurFailed.userMessageVi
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
