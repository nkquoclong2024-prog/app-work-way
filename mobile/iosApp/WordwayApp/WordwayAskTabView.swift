import PhotosUI
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

/// 3-style Camera Ask stage (`AskInputStyle`: `Chụp` · `Nói` · `Nhập`) with live viewfinder,
/// pre-speech frame anchoring, compact inline floating text composer, gallery auto-inference,
/// and unified Tactile Crisp result cards (ADR-0010).
struct AskTabView: View {
    var store: WordwayStore
    var cameraController: IosCameraController
    var audioRecorder: IosAudioRecorderAdapter
    var speechRecognizer: IosSpeechRecognizerAdapter
    var onOpenSettings: () -> Void = {}
    var onDarkStageChanged: (Bool) -> Void = { _ in }
    var onResultsSheetOpenChanged: (Bool) -> Void = { _ in }
    var onTextComposerActiveChanged: (Bool) -> Void = { _ in }
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var useLiveViewfinder: Bool = true
    @State private var thinkingPulse: Bool = false
    @State private var isRecordingAudioFallback: Bool = false
    @State private var isVoiceSessionActive: Bool = false
    @State private var livePartialTranscript: String = ""
    @State private var liveRmsLevel: Float = 0
    @State private var flashActive: Bool = false
    @State private var flashTask: Task<Void, Never>? = nil
    @State private var voiceListenTask: Task<Void, Never>? = nil
    @State private var audioFallbackTask: Task<Void, Never>? = nil
    @State private var showScenarioSheet: Bool = false
    @State private var showPersonaSheet: Bool = false
    @State private var showCropSheet: Bool = false
    @State private var showCloudConsentDialog: Bool = false
    @State private var pickedPhotoItem: PhotosPickerItem? = nil
    @State private var textDraft: String = ""
    @State private var includePhotoInText: Bool = true
    @State private var isEditingFollowUpText: Bool = false
    @State private var followUpDraft: String = ""
    @State private var saveCelebrationNonce: Int = 0
    @State private var hasEphemeralLiveVoiceAnchor: Bool = false

    private var askState: AskSessionState { store.askState }
    private var showResultOverlay: Bool { askState.showResultOverlay }
    private var inputStyle: AskInputStyle { askState.inputStyle }
    private var hapticsEnabled: Bool { store.learnerState.learner.hapticsEnabled }

    private var anchoredPhotoUri: String? {
        askState.rawPhotoUri ?? store.selectedPhotoUri
    }

    private var isListeningAny: Bool {
        isVoiceSessionActive || speechRecognizer.isListening || isRecordingAudioFallback
    }

    private var activeVoiceLevel: Float {
        if speechRecognizer.isListening {
            return max(liveRmsLevel, speechRecognizer.normalizedRmsLevel)
        }
        return isRecordingAudioFallback ? audioRecorder.normalizedLevel : liveRmsLevel
    }

    private var activeTranscriptPreview: String {
        if !livePartialTranscript.isEmpty { return livePartialTranscript }
        return speechRecognizer.partialTranscript
    }

    private var isTextComposerVisible: Bool {
        (!showResultOverlay && inputStyle == AskInputStyle.text) || (showResultOverlay && isEditingFollowUpText)
    }

    private var targetLanguageName: String {
        let lang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        return WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang)
    }

    private static func cropObjectPhotoOffMain(from rawPhotoUri: String?, batterySaver: Bool) async -> String? {
        guard let rawPhotoUri, !rawPhotoUri.isEmpty else { return nil }
        #if canImport(UIKit)
        guard !rawPhotoUri.hasPrefix("demo://") else { return rawPhotoUri }
        return await Task.detached(priority: .userInitiated) {
            let sourceUrl: URL? = {
                if let url = URL(string: rawPhotoUri), url.isFileURL { return url }
                if FileManager.default.fileExists(atPath: rawPhotoUri) { return URL(fileURLWithPath: rawPhotoUri) }
                return nil
            }()
            if let url = sourceUrl,
               let cropped = IosPhotoCompressor.cropSquareObjectPhoto(
                   sourceUrl: url,
                   centerX: 0.5,
                   centerY: 0.5,
                   zoom: 1.45,
                   batterySaver: batterySaver
               ) {
                return cropped.absoluteString
            }
            return rawPhotoUri
        }.value
        #else
        return rawPhotoUri
        #endif
    }

    private func submitPointAndSpeakAsk(
        question: String? = nil,
        capturedPhotoUri: String? = nil,
        audioUri: String? = nil,
        keepCurrentFrame: Bool = false
    ) {
        let cleaned = question?.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveQuestion = (cleaned?.isEmpty == false) ? cleaned : nil
        let includePhoto = askState.activeScenarioSession == nil
        if keepCurrentFrame {
            store.core.ask.askFollowUp(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                includePhoto: includePhoto
            )
            return
        }
        let rawUri = capturedPhotoUri ?? anchoredPhotoUri
        hasEphemeralLiveVoiceAnchor = false
        if let rawUri {
            store.selectedPhotoUri = rawUri
            useLiveViewfinder = false
            if rawUri == askState.rawPhotoUri {
                store.core.ask.askPhoto(
                    questionText: effectiveQuestion,
                    audioUri: audioUri,
                    rawPhotoUri: nil,
                    croppedPhotoUri: nil,
                    includePhoto: includePhoto
                )
            } else {
                let batterySaver = store.learnerState.learner.batterySaver
                Task {
                    let cropped = await Self.cropObjectPhotoOffMain(from: rawUri, batterySaver: batterySaver)
                    await MainActor.run {
                        store.core.ask.askPhoto(
                            questionText: effectiveQuestion,
                            audioUri: audioUri,
                            rawPhotoUri: rawUri,
                            croppedPhotoUri: cropped,
                            includePhoto: includePhoto
                        )
                    }
                }
            }
        } else {
            store.core.ask.askPhoto(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                rawPhotoUri: nil,
                croppedPhotoUri: nil,
                includePhoto: includePhoto
            )
        }
    }

    private func captureFrameIfLive(completion: @escaping (String?) -> Void) {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        guard showLive else {
            completion(anchoredPhotoUri)
            return
        }
        flashActive = true
        flashTask?.cancel()
        flashTask = Task {
            try? await Task.sleep(for: .milliseconds(140))
            guard !Task.isCancelled else { return }
            flashActive = false
        }
        Task {
            let uri = await cameraController.capturePhoto(batterySaver: store.learnerState.learner.batterySaver)
            if let uri {
                store.selectedPhotoUri = uri
                useLiveViewfinder = false
            }
            completion(uri ?? anchoredPhotoUri)
        }
    }

    private func triggerSilentShutter() {
        guard !askState.isStreaming && !cameraController.isCapturing else { return }
        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
        captureFrameIfLive { capturedUri in
            submitPointAndSpeakAsk(
                question: nil,
                capturedPhotoUri: capturedUri,
                audioUri: nil,
                keepCurrentFrame: false
            )
        }
    }

    private func triggerTapToSpeak(isFollowUp: Bool, showLive: Bool) {
        guard !askState.isStreaming else { return }
        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)

        if isVoiceSessionActive || speechRecognizer.isListening {
            store.core.speechRecognizer.stopListening()
            return
        }

        if isRecordingAudioFallback {
            audioFallbackTask?.cancel()
            audioFallbackTask = nil
            isRecordingAudioFallback = false
            store.setMicrophoneDucking(false)
            let rec = audioRecorder.stopRecording()
            finishVoiceTurn(
                transcript: nil,
                audioUri: rec.audioUri,
                isFollowUp: isFollowUp
            )
            return
        }

        let startKmpSpeechCapture: (String?) -> Void = { frameUri in
            voiceListenTask?.cancel()
            isVoiceSessionActive = true
            livePartialTranscript = ""
            liveRmsLevel = 0

            voiceListenTask = Task {
                do {
                    let result = try await store.core.speechRecognizer.listenOnce(
                        languageTag: "vi-VN",
                        onPartial: { partial in
                            Task { @MainActor in
                                livePartialTranscript = partial
                            }
                        },
                        onRmsChanged: { rms in
                            Task { @MainActor in
                                liveRmsLevel = rms.floatValue
                            }
                        }
                    )
                    guard !Task.isCancelled else { return }
                    await MainActor.run {
                        isVoiceSessionActive = false
                        livePartialTranscript = ""
                        liveRmsLevel = 0
                        switch onEnum(of: result) {
                        case .transcript(let transcript):
                            let spoken = transcript.text.trimmingCharacters(in: .whitespacesAndNewlines)
                            if !spoken.isEmpty {
                                submitPointAndSpeakAsk(
                                    question: spoken,
                                    capturedPhotoUri: frameUri,
                                    audioUri: nil,
                                    keepCurrentFrame: isFollowUp
                                )
                            } else {
                                clearEphemeralLiveVoiceAnchorIfNeeded()
                                store.core.ask.setStatusNotice(
                                    messageVi: "Chưa nghe rõ câu hỏi. Hãy thử nói lại hoặc chuyển sang Nhập."
                                )
                            }
                        case .cancelled:
                            clearEphemeralLiveVoiceAnchorIfNeeded()
                        case .unavailable:
                            startAudioFallbackCapture(frameUri: frameUri, isFollowUp: isFollowUp)
                        case .failed(let failed):
                            if failed.shouldFallbackToAudio {
                                startAudioFallbackCapture(frameUri: frameUri, isFollowUp: isFollowUp)
                            } else {
                                clearEphemeralLiveVoiceAnchorIfNeeded()
                                let trimmedReason = failed.reason.trimmingCharacters(in: .whitespacesAndNewlines)
                                let notice = trimmedReason.isEmpty
                                    ? "Chưa nghe rõ câu hỏi. Hãy thử nói lại nhé."
                                    : trimmedReason
                                store.core.ask.setStatusNotice(messageVi: notice)
                            }
                        }
                    }
                } catch {
                    await MainActor.run {
                        isVoiceSessionActive = false
                        livePartialTranscript = ""
                        liveRmsLevel = 0
                        startAudioFallbackCapture(frameUri: frameUri, isFollowUp: isFollowUp)
                    }
                }
            }
        }

        if isFollowUp {
            startKmpSpeechCapture(askState.rawPhotoUri)
            return
        }

        let hasAnchoredGalleryPhoto = !useLiveViewfinder && anchoredPhotoUri != nil
        let voicePlan = IosCameraCapturePlanner.planVoiceStart(
            hasAnchoredGalleryPhoto: hasAnchoredGalleryPhoto,
            isLiveCameraActive: showLive
        )
        if voicePlan.shouldCaptureLiveFrameBeforeAsr {
            // Capture and anchor live camera frame BEFORE opening ASR so moving phone won't blur.
            captureFrameIfLive { capturedUri in
                if let capturedUri {
                    hasEphemeralLiveVoiceAnchor = true
                    let batterySaver = store.learnerState.learner.batterySaver
                    Task {
                        let cropped = await Self.cropObjectPhotoOffMain(from: capturedUri, batterySaver: batterySaver)
                        await MainActor.run {
                            store.core.ask.attachCapturedPhoto(
                                rawPhotoUri: capturedUri,
                                croppedPhotoUri: cropped,
                                tapNormalizedX: 0.5,
                                tapNormalizedY: 0.5,
                                triggerCutout: true
                            )
                            startKmpSpeechCapture(capturedUri)
                        }
                    }
                } else {
                    startKmpSpeechCapture(nil)
                }
            }
        } else {
            hasEphemeralLiveVoiceAnchor = false
            startKmpSpeechCapture(anchoredPhotoUri)
        }
    }

    private func submitInlineTextAsk(showLive: Bool) {
        let effectiveIncludePhoto = includePhotoInText && askState.activeScenarioSession == nil
        let hasAnchored = !useLiveViewfinder && anchoredPhotoUri != nil
        let plan = IosCameraCapturePlanner.planTextSubmission(
            question: textDraft,
            includePhoto: effectiveIncludePhoto,
            hasAnchoredPhoto: hasAnchored,
            isLiveCameraActive: showLive
        )
        guard plan.canSubmit else { return }

        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.medium, enabled: hapticsEnabled)
        textDraft = ""

        if plan.shouldCaptureLiveFrameBeforeSubmit {
            captureFrameIfLive { capturedUri in
                let batterySaver = store.learnerState.learner.batterySaver
                if let capturedUri {
                    Task {
                        let cropped = await Self.cropObjectPhotoOffMain(from: capturedUri, batterySaver: batterySaver)
                        await MainActor.run {
                            store.core.ask.attachCapturedPhoto(
                                rawPhotoUri: capturedUri,
                                croppedPhotoUri: cropped,
                                tapNormalizedX: 0.5,
                                tapNormalizedY: 0.5,
                                triggerCutout: true
                            )
                            store.core.ask.askText(
                                questionText: plan.normalizedQuestion,
                                photoUri: capturedUri,
                                includePhoto: true
                            )
                        }
                    }
                } else {
                    store.core.ask.askText(
                        questionText: plan.normalizedQuestion,
                        photoUri: nil,
                        includePhoto: true
                    )
                }
            }
        } else {
            store.core.ask.askText(
                questionText: plan.normalizedQuestion,
                photoUri: plan.shouldAttachPhoto ? anchoredPhotoUri : nil,
                includePhoto: plan.shouldAttachPhoto
            )
        }
    }

    private func submitFollowUpTextAsk() {
        let trimmed = followUpDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        store.playSoundEffect(.tap)
        WordwayHaptics.impact(.light, enabled: hapticsEnabled)
        followUpDraft = ""
        isEditingFollowUpText = false
        submitPointAndSpeakAsk(question: trimmed, keepCurrentFrame: true)
    }

    private func startAudioFallbackCapture(frameUri: String?, isFollowUp: Bool) {
        audioFallbackTask?.cancel()
        store.setMicrophoneDucking(true)
        let startedMic = audioRecorder.startRecording()
        isRecordingAudioFallback = true
        let waitMs = startedMic ? 3200 : 850
        audioFallbackTask = Task {
            try? await Task.sleep(for: .milliseconds(waitMs))
            guard !Task.isCancelled else { return }
            if isRecordingAudioFallback && !askState.isStreaming {
                isRecordingAudioFallback = false
                store.setMicrophoneDucking(false)
                let rec = startedMic ? audioRecorder.stopRecording() : nil
                finishVoiceTurn(
                    transcript: nil,
                    audioUri: rec?.audioUri,
                    isFollowUp: isFollowUp,
                    frameUriOverride: frameUri
                )
            }
        }
    }

    private func finishVoiceTurn(
        transcript: String?,
        audioUri: String?,
        isFollowUp: Bool,
        frameUriOverride: String? = nil
    ) {
        submitPointAndSpeakAsk(
            question: transcript,
            capturedPhotoUri: frameUriOverride ?? askState.rawPhotoUri,
            audioUri: audioUri,
            keepCurrentFrame: isFollowUp
        )
    }

    private func clearEphemeralLiveVoiceAnchorIfNeeded() {
        guard hasEphemeralLiveVoiceAnchor else { return }
        hasEphemeralLiveVoiceAnchor = false
        store.clearAttachedPhoto()
        useLiveViewfinder = true
        if cameraController.availability == .liveReady {
            cameraController.startSession()
        }
    }

    private func stopAllVoiceActivity() {
        voiceListenTask?.cancel()
        voiceListenTask = nil
        audioFallbackTask?.cancel()
        audioFallbackTask = nil
        isVoiceSessionActive = false
        isRecordingAudioFallback = false
        livePartialTranscript = ""
        liveRmsLevel = 0
        store.setMicrophoneDucking(false)
        store.core.speechRecognizer.cancel()
        speechRecognizer.cancel()
        audioRecorder.cancelAndRelease()
        clearEphemeralLiveVoiceAnchorIfNeeded()
    }

    private func resetToLiveCamera() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        flashTask?.cancel()
        flashTask = nil
        hasEphemeralLiveVoiceAnchor = false
        stopAllVoiceActivity()
        isEditingFollowUpText = false
        followUpDraft = ""
        includePhotoInText = true
        store.clearAttachedPhoto()
        store.core.ask.resetToViewfinder()
        useLiveViewfinder = true
        if cameraController.availability == .liveReady {
            cameraController.startSession()
        }
    }

    var body: some View {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        let isCameraPermissionBlocked =
            cameraController.availability == .permissionRequired
            || cameraController.availability == .permissionDenied
        let anyModal =
            showScenarioSheet ||
            showPersonaSheet ||
            showCropSheet ||
            showCloudConsentDialog ||
            askState.pendingDuplicate != nil ||
            store.modelPacksState.activePrompt != nil
        let shouldShowOfflineSetupCard = IosCameraCapturePlanner.shouldShowOfflineModelSetupCard(
            isOfflineCoreReady: store.askState.isOfflineCoreReady,
            isOfflineProcessing: store.learnerState.processingMode == ProcessingMode.offline,
            isCameraPermissionBlocked: isCameraPermissionBlocked
        )

        ZStack(alignment: .top) {
            // 1. Live viewfinder or frozen frame background
            cameraBackdrop(showLive: showLive)

            // 2. Viewfinder reticle OR First-Run Offline Model Onboarding Card (never occludes Camera permission CTA!)
            if !showResultOverlay {
                if shouldShowOfflineSetupCard {
                    firstRunOfflineModelOnboardingCard()
                } else {
                    viewfinderReticle(showLive: showLive)
                }
            }

            // 3. Top bar: Offline/Cloud + Persona + Track + QueuedAsk badge + Scenario pill
            topOverlayBar(showLive: showLive)

            // 4. Main bottom area: 3-Style Camera Dock OR Floating Tactile Crisp Result Overlay
            if showResultOverlay {
                resultOverlayLayer(showLive: showLive)
            } else {
                threeStyleControlDock(showLive: showLive)
            }

            // 5. Capture flash & card-save celebration burst
            if flashActive {
                Color.white.opacity(0.32).ignoresSafeArea()
            }
            WordwayCelebrationBurst(triggerKey: saveCelebrationNonce)

            // 6. Sheets & Dialogs
            if showScenarioSheet {
                scenariosBottomSheet()
            }
            if showPersonaSheet {
                personaPickerSheet()
            }
            if showCropSheet, let srcUri = anchoredPhotoUri {
                WordwayPhotoCropSheet(
                    sourcePhotoUri: srcUri,
                    batterySaver: store.learnerState.learner.batterySaver,
                    onApplyCroppedUri: { cropped in
                        store.core.ask.applyManualCrop(croppedPhotoUri: cropped)
                        showCropSheet = false
                    },
                    onDismiss: { showCropSheet = false }
                )
            }
            if showCloudConsentDialog {
                WordwayCloudConsentDialog(
                    onConfirm: {
                        store.confirmCloudProcessingConsent()
                        showCloudConsentDialog = false
                    },
                    onDismiss: { showCloudConsentDialog = false }
                )
            }
            if let dup = askState.pendingDuplicate {
                WordwayDialogOverlay(
                    title: "Từ '\(dup.existingTerm)' đã có trong Bộ thẻ",
                    message: "Thẻ hiện có mang nghĩa '\(dup.existingSense)'. Bạn muốn tạo thẻ riêng cho nghĩa '\(dup.candidate.sense)' hay gộp ảnh vào thẻ cũ?",
                    confirmText: "Tạo thẻ nghĩa mới",
                    confirmTone: .burntOrange,
                    dismissText: "Hủy",
                    secondaryActionText: "Gộp vào thẻ cũ",
                    onSecondaryAction: {
                        _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: false)
                    },
                    badgeIcon: .library,
                    headerTint: WordwayColors.heroPeachBg,
                    onConfirm: {
                        _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: true)
                    },
                    onDismiss: {
                        store.core.ask.dismissPendingDuplicate()
                    }
                )
            }
            if let prompt = store.modelPacksState.activePrompt {
                WordwayPackPromptDialog(
                    prompt: prompt,
                    onAllowCellularAndRetry: {
                        _ = store.core.modelPacks.resolvePrompt(
                            choice: PackPromptChoice.allowCellularAndRetry
                        )
                    },
                    onDismiss: {
                        _ = store.core.modelPacks.resolvePrompt(choice: PackPromptChoice.dismiss)
                    }
                )
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(WordwayColors.cameraDark)
        .onAppear {
            onDarkStageChanged(true)
            onResultsSheetOpenChanged(showResultOverlay)
            onTextComposerActiveChanged(isTextComposerVisible)
            cameraController.refreshAvailability()
            audioRecorder.refreshAvailability()
            speechRecognizer.refreshAvailability()
            if useLiveViewfinder {
                cameraController.startSession()
            }
        }
        .onDisappear {
            flashTask?.cancel()
            flashTask = nil
            stopAllVoiceActivity()
            cameraController.stopSession()
            onTextComposerActiveChanged(false)
        }
        .onChange(of: showResultOverlay) { _, next in
            onResultsSheetOpenChanged(next)
            if !next {
                isEditingFollowUpText = false
            }
            onTextComposerActiveChanged(isTextComposerVisible)
        }
        .onChange(of: isTextComposerVisible) { _, active in
            onTextComposerActiveChanged(active)
        }
        .onChange(of: anyModal) { _, next in
            onSheetPresentedChanged(next)
        }
        .onChange(of: askState.saveBurstNonce) { oldVal, newVal in
            if newVal > oldVal {
                saveCelebrationNonce += 1
                store.playSoundEffect(.cardSaved)
                WordwayHaptics.success(enabled: hapticsEnabled)
            }
        }
        .onChange(of: pickedPhotoItem) { _, newItem in
            guard let newItem else { return }
            let batterySaver = store.learnerState.learner.batterySaver
            let activeStyle = askState.inputStyle
            Task {
                var savedResult: (rawUri: String, croppedUri: String?)? = nil
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    #if canImport(UIKit)
                    savedResult = await Task.detached(priority: .userInitiated) {
                        guard let uiImage = UIImage(data: data),
                              let savedUrl = IosPhotoCompressor.compressAndStripExif(
                                  image: uiImage,
                                  batterySaver: batterySaver
                              ) else {
                            return nil
                        }
                        let rawUri = savedUrl.absoluteString
                        let cropped = IosPhotoCompressor.cropSquareObjectPhoto(
                            sourceUrl: savedUrl,
                            centerX: 0.5,
                            centerY: 0.5,
                            zoom: 1.45,
                            batterySaver: batterySaver
                        )?.absoluteString ?? rawUri
                        return (rawUri: rawUri, croppedUri: cropped)
                    }.value
                    #endif
                }
                await MainActor.run {
                    if let saved = savedResult {
                        let plan = IosCameraCapturePlanner.planGallerySelection()
                        hasEphemeralLiveVoiceAnchor = false
                        _ = store.core.ask.endScenario()
                        useLiveViewfinder = !plan.shouldSwitchToStaticBackdrop
                        includePhotoInText = true
                        store.selectedPhotoUri = saved.rawUri
                        store.core.ask.attachCapturedPhoto(
                            rawPhotoUri: saved.rawUri,
                            croppedPhotoUri: saved.croppedUri,
                            tapNormalizedX: 0.5,
                            tapNormalizedY: 0.5,
                            triggerCutout: true
                        )
                        if activeStyle == AskInputStyle.photo && plan.shouldAutoInferImmediately {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.impact(.light, enabled: hapticsEnabled)
                            store.core.ask.askPhoto(
                                questionText: nil,
                                audioUri: nil,
                                rawPhotoUri: nil,
                                croppedPhotoUri: nil,
                                includePhoto: true
                            )
                        }
                    } else {
                        store.core.ask.setStatusNotice(messageVi: "Không đọc được ảnh vừa chọn. Hãy thử ảnh khác.")
                    }
                    pickedPhotoItem = nil
                }
            }
        }
    }

    @ViewBuilder
    private func cameraBackdrop(showLive: Bool) -> some View {
        if showLive {
            #if canImport(UIKit)
            IosLiveCameraPreview(controller: cameraController)
                .ignoresSafeArea()
            #else
            WordwayColors.cameraDark.ignoresSafeArea()
            #endif
        } else {
            AskAsyncLocalImage(uriString: anchoredPhotoUri) { image in
                image
                    .resizable()
                    .scaledToFill()
                    .ignoresSafeArea()
            } placeholder: {
                RadialGradient(
                    colors: [Color(hex: 0x2B2019), Color(hex: 0x1A1410), WordwayColors.cameraDark],
                    center: UnitPoint(x: 0.5, y: 0.42),
                    startRadius: 20,
                    endRadius: 340
                )
                .ignoresSafeArea()
            }
        }

        // Top & bottom contrast scrims
        VStack(spacing: 0) {
            LinearGradient(
                colors: [WordwayColors.cameraDark.opacity(0.76), .clear],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: 160)
            Spacer()
            LinearGradient(
                colors: [.clear, WordwayColors.cameraDark.opacity(showResultOverlay ? 0.90 : 0.86)],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: showResultOverlay ? 420 : 310)
        }
        .ignoresSafeArea()
    }

    @ViewBuilder
    private func topOverlayBar(showLive: Bool) -> some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                let isOffline = store.learnerState.processingMode == ProcessingMode.offline
                let processingLabel = isOffline ? "Ngoại tuyến" : "Đám mây"
                Button(action: onOpenSettings) {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(isOffline ? WordwayColors.brandGreen : WordwayColors.brandTangerine)
                            .frame(width: 8, height: 8)
                        Text(processingLabel)
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                }
                .buttonStyle(.plain)

                let currentPersona = store.learnerState.learner.persona
                Button {
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    showPersonaSheet = true
                } label: {
                    HStack(spacing: 5) {
                        Text(WordwayDisplayLabels.shared.personaShortLabelVi(persona: currentPersona))
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkOnDark)
                        WordwayIcon(glyph: .chevronDown, tint: WordwayColors.brandTangerine, size: 12)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 7)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.brandTangerine.opacity(0.6), lineWidth: 1))
                }
                .buttonStyle(.plain)

                Spacer()

                Button(action: onOpenSettings) {
                    let badge = store.learnerState.activeTrack.map {
                        "\($0.targetLanguage.isoCode.uppercased()) · \($0.level.name)"
                    } ?? "EN · A2"
                    Text(badge)
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(WordwayColors.cameraGlass)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                }
                .buttonStyle(.plain)
            }

            // QueuedAsk drain badge (Android parity)
            if askState.queuedAskCount > 0 {
                Button {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    store.drainQueuedAsks()
                } label: {
                    HStack(spacing: 6) {
                        WordwayIcon(glyph: .refresh, tint: WordwayColors.brandTangerine, size: 13)
                        Text("\(askState.queuedAskCount) lượt hỏi chờ gửi · Gửi ngay")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.brandTangerine.opacity(0.8), lineWidth: 1.2))
                }
                .buttonStyle(.plain)
            }

            if let scenario = askState.activeScenario {
                Button { _ = store.core.ask.endScenario() } label: {
                    HStack(spacing: 7) {
                        Circle().fill(WordwayColors.brandTangerine).frame(width: 8, height: 8)
                        Text("Tình huống: \(scenario.titleVi) · Thoát")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkOnDark)
                            .lineLimit(1)
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 6)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.brandTangerine, lineWidth: 1))
                }
                .buttonStyle(.plain)
            }

            // Quick photo actions whenever viewing a static captured/gallery photo
            if !showLive && anchoredPhotoUri != nil && askState.activeScenario == nil {
                HStack(spacing: 8) {
                    Button {
                        WordwayHaptics.selection(enabled: hapticsEnabled)
                        showCropSheet = true
                    } label: {
                        HStack(spacing: 5) {
                            WordwayIcon(glyph: .edit, tint: WordwayColors.inkOnDark, size: 13)
                            Text("Cắt lại vật thể")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(WordwayColors.cameraGlass)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                    }
                    .buttonStyle(.plain)

                    Button(action: resetToLiveCamera) {
                        HStack(spacing: 5) {
                            WordwayIcon(glyph: .camera, tint: WordwayColors.inkPrimary, size: 13)
                            Text("Quay lại camera")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkPrimary)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(WordwayColors.brandTangerine)
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 10)
    }

    @ViewBuilder
    private func viewfinderReticle(showLive: Bool) -> some View {
        VStack {
            Spacer()
            ZStack {
                RoundedRectangle(cornerRadius: 28, style: .continuous)
                    .strokeBorder(Color.white.opacity(0.50), style: StrokeStyle(lineWidth: 2, dash: [22, 16]))
                    .frame(width: 248, height: 248)

                if !showLive && anchoredPhotoUri == nil {
                    VStack(spacing: 10) {
                        WordwayMascotView(pose: .camera, height: 84, animated: false, showShadow: false)
                        Text("Đưa vật vào khung")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkOnDark)
                            .padding(.horizontal, 14)
                            .padding(.vertical, 6)
                            .background(WordwayColors.cameraGlass)
                            .clipShape(Capsule())
                        if cameraController.availability == .permissionRequired ||
                            cameraController.availability == .permissionDenied {
                            Button {
                                store.playSoundEffect(.tap)
                                cameraController.requestPermission()
                            } label: {
                                Text("Bật camera thật")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .padding(.horizontal, 14)
                                    .padding(.vertical, 8)
                                    .background(WordwayColors.brandTangerine)
                                    .clipShape(Capsule())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            Spacer()
            Spacer()
        }
    }

    // MARK: - 3-Style Camera Dock (Chụp · Nói · Nhập)

    @ViewBuilder
    private func threeStyleControlDock(showLive: Bool) -> some View {
        VStack(spacing: 12) {
            Spacer()

            // Live ASR waveform / transcript pill while listening
            if isListeningAny {
                HStack(spacing: 10) {
                    Circle()
                        .fill(WordwayColors.actionGreenPrimary)
                        .frame(width: 10, height: 10)
                        .scaleEffect(1.0 + CGFloat(activeVoiceLevel) * 0.6)
                        .animation(.easeOut(duration: 0.08), value: activeVoiceLevel)
                    Text(
                        activeTranscriptPreview.isEmpty
                            ? "Đang lắng nghe... hãy hỏi về vật trước mặt"
                            : activeTranscriptPreview
                    )
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkOnDark)
                    .lineLimit(2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .background(WordwayColors.cameraGlass)
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(WordwayColors.actionGreenPrimary, lineWidth: 1.5))
                .padding(.horizontal, 18)
            } else if inputStyle != AskInputStyle.text {
                let helperText: String = {
                    switch inputStyle {
                    case .photo:
                        return "Chạm Chụp hoặc chọn Ảnh thư viện để hỏi ngay"
                    case .voice:
                        return "Chạm Micro để giữ khung hình và nói câu hỏi tiếng Việt"
                    default:
                        return "Nhập câu hỏi kèm ảnh vật thể"
                    }
                }()
                Text(helperText)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.86))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
            }

            // 3-style pill selector: Chụp · Nói · Nhập (`AskInputStyle`)
            inputStyleSelectorPill()

            if inputStyle == AskInputStyle.text {
                inlineFloatingTextComposer(showLive: showLive)
            } else {
                HStack(spacing: 22) {
                    PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                        VStack(spacing: 4) {
                            ZStack {
                                Circle()
                                    .fill(WordwayColors.cameraGlass)
                                    .frame(width: 50, height: 50)
                                    .overlay(
                                        Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.4)
                                    )
                                WordwayIcon(glyph: .photo, tint: WordwayColors.inkOnDark, size: 21)
                            }
                            Text("Thư viện")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Chọn ảnh từ thư viện")

                    if inputStyle == AskInputStyle.photo {
                        // Hero Shutter CTA
                        VStack(spacing: 4) {
                            Button(action: triggerSilentShutter) {
                                ZStack {
                                    Circle()
                                        .stroke(Color.white, lineWidth: 3.5)
                                        .frame(width: 78, height: 78)
                                    Circle()
                                        .fill(WordwayColors.brandTangerine)
                                        .frame(width: 64, height: 64)
                                    WordwayIcon(glyph: .camera, tint: WordwayColors.inkPrimary, size: 28)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Chụp ảnh để hỏi")
                            Text("Chụp")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                    } else {
                        // Hero Voice CTA
                        VStack(spacing: 4) {
                            Button { triggerTapToSpeak(isFollowUp: false, showLive: showLive) } label: {
                                ZStack {
                                    Circle()
                                        .fill(isListeningAny ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangePrimary)
                                        .frame(width: 78, height: 78)
                                        .overlay(Circle().stroke(Color.white, lineWidth: 3.5))
                                    WordwayIcon(glyph: .mic, tint: WordwayColors.inkOnDark, size: 30)
                                }
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(isListeningAny ? "Dừng nghe" : "Chạm nói để hỏi")
                            Text(isListeningAny ? "Đang nghe" : "Chạm nói")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkOnDark)
                        }
                    }

                    dockSecondaryButton(
                        glyph: .scenarios,
                        label: "Tình huống",
                        highlighted: askState.activeScenario != nil
                    ) {
                        showScenarioSheet = true
                    }
                }
                .padding(.horizontal, 16)
            }
        }
        .padding(.bottom, inputStyle == AskInputStyle.text ? 16 : 102)
    }

    @ViewBuilder
    private func inputStyleSelectorPill() -> some View {
        let styles: [(style: AskInputStyle, glyph: WordwayIconGlyph)] = [
            (.photo, .camera),
            (.voice, .mic),
            (.text, .keyboard),
        ]
        HStack(spacing: 4) {
            ForEach(styles, id: \.style.name) { entry in
                let selected = inputStyle == entry.style
                Button {
                    if isListeningAny && entry.style != AskInputStyle.voice {
                        stopAllVoiceActivity()
                    }
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    store.setAskInputStyle(entry.style)
                } label: {
                    HStack(spacing: 6) {
                        WordwayIcon(
                            glyph: entry.glyph,
                            tint: selected ? WordwayColors.inkPrimary : WordwayColors.inkOnDark,
                            size: 14
                        )
                        Text(entry.style.labelVi)
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(selected ? WordwayColors.inkPrimary : WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                    .background(selected ? WordwayColors.brandTangerine : Color.clear)
                    .clipShape(Capsule())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Kiểu hỏi \(entry.style.labelVi)")
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(4)
        .background(WordwayColors.cameraGlass)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2))
    }

    @ViewBuilder
    private func inlineFloatingTextComposer(showLive: Bool) -> some View {
        let langLower = targetLanguageName.lowercased()
        let suggestions = [
            "Vật này \(langLower) gọi là gì?",
            "Đặt 1 câu giao tiếp ngắn bằng \(langLower)",
            "Phân biệt các cách gọi tự nhiên",
        ]
        let hasText = !textDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty

        VStack(spacing: 8) {
            if textDraft.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(suggestions, id: \.self) { prompt in
                            Button {
                                textDraft = prompt
                                store.playSoundEffect(.tap)
                            } label: {
                                Text(prompt)
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 7)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(Capsule())
                                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 16)
                }
            }

            HStack(alignment: .center, spacing: 10) {
                // 56pt Photo Thumbnail Preview + detach × button (or re-attach / gallery)
                if askState.activeScenario == nil {
                    if includePhotoInText {
                        ZStack(alignment: .topTrailing) {
                            if let uri = anchoredPhotoUri {
                                AskAsyncLocalImage(uriString: uri) { image in
                                    image
                                        .resizable()
                                        .scaledToFill()
                                        .frame(width: 56, height: 56)
                                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                } placeholder: {
                                    livePhotoThumbnailBadge(isLive: showLive)
                                }
                            } else {
                                livePhotoThumbnailBadge(isLive: showLive)
                            }

                            Button {
                                WordwayHaptics.selection(enabled: hapticsEnabled)
                                includePhotoInText = false
                                store.clearAttachedPhoto()
                                useLiveViewfinder = true
                            } label: {
                                WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 10, strokeWidth: 2.5)
                                    .frame(width: 22, height: 22)
                                    .background(WordwayColors.cameraDark.opacity(0.86))
                                    .clipShape(Circle())
                                    .overlay(Circle().stroke(Color.white, lineWidth: 1.2))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Bỏ đính kèm ảnh")
                            .offset(x: 5, y: -5)
                        }
                        .frame(width: 56, height: 56)
                    } else {
                        Button {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            includePhotoInText = true
                        } label: {
                            VStack(spacing: 2) {
                                WordwayIcon(glyph: .camera, tint: WordwayColors.actionOrangePrimary, size: 18)
                                Text("Gắn ảnh")
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(WordwayColors.actionOrangeInk)
                            }
                            .frame(width: 56, height: 56)
                            .background(WordwayColors.surfaceTonal)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Đính kèm ảnh khung hình hiện tại")
                    }

                    PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                        WordwayIcon(glyph: .photo, tint: WordwayColors.inkSecondary, size: 19)
                            .frame(width: 40, height: 40)
                            .background(WordwayColors.surfaceTonal)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.2)
                            )
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Chọn ảnh từ thư viện")
                }

                TextField("Nhập câu hỏi về vật này...", text: $textDraft, axis: .vertical)
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                    .tint(WordwayColors.actionOrangePrimary)
                    .lineLimit(1...3)
                    .submitLabel(.send)
                    .onSubmit {
                        submitInlineTextAsk(showLive: showLive)
                    }
                    .frame(maxWidth: .infinity)

                Button {
                    submitInlineTextAsk(showLive: showLive)
                } label: {
                    WordwayIcon(
                        glyph: .forward,
                        tint: hasText ? WordwayColors.inkOnDark : WordwayColors.inkTertiary,
                        size: 18
                    )
                    .frame(width: 44, height: 44)
                    .background(hasText ? WordwayColors.actionOrangePrimary : WordwayColors.surfaceMuted)
                    .clipShape(Circle())
                }
                .buttonStyle(.plain)
                .disabled(!hasText || askState.isStreaming)
                .accessibilityLabel("Gửi câu hỏi")
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .background(WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
            )
            .background(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .fill(WordwayColors.lipNeutral)
                    .offset(y: 3)
            )
            .padding(.horizontal, 14)
        }
    }

    @ViewBuilder
    private func livePhotoThumbnailBadge(isLive: Bool) -> some View {
        VStack(spacing: 3) {
            WordwayIcon(glyph: .camera, tint: WordwayColors.actionOrangePrimary, size: 18)
            Text(isLive ? "Ảnh live" : "Ảnh")
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.actionOrangeInk)
                .lineLimit(1)
        }
        .frame(width: 56, height: 56)
        .background(WordwayColors.heroPeachBg)
        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 14, style: .continuous)
                .stroke(WordwayColors.brandTangerine, lineWidth: 1.5)
        )
    }

    @ViewBuilder
    private func dockSecondaryButton(
        glyph: WordwayIconGlyph,
        label: String,
        highlighted: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        VStack(spacing: 4) {
            Button(action: action) {
                WordwayIcon(
                    glyph: glyph,
                    tint: highlighted ? WordwayColors.inkPrimary : WordwayColors.inkOnDark,
                    size: 20
                )
                .frame(width: 50, height: 50)
                .background(highlighted ? WordwayColors.brandTangerine : WordwayColors.cameraGlass)
                .clipShape(Circle())
                .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
            }
            .buttonStyle(.plain)
            .accessibilityLabel(label)
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkOnDark.opacity(0.88))
        }
    }

    // MARK: - Result Overlay (Unified Light Tactile Crisp Cards)

    @ViewBuilder
    private func resultOverlayLayer(showLive: Bool) -> some View {
        let candidates = askState.candidates
        let safeIndex = candidates.isEmpty ? 0 : min(Int(askState.selectedCandidateIndex), candidates.count - 1)
        let activeCandidate = candidates.isEmpty ? nil : candidates[safeIndex]

        VStack(spacing: 12) {
            Spacer().frame(height: anchoredPhotoUri != nil ? 110 : 68)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if let q = askState.askedQuestion, !q.isEmpty {
                        HStack(spacing: 8) {
                            Spacer()
                            VStack(alignment: .trailing, spacing: 6) {
                                Text(q)
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .padding(.horizontal, 14)
                                    .padding(.vertical, 9)
                                    .background(WordwayColors.heroPeachBg)
                                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                                            .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                                    )

                                // Quick editable transcript chip ("Sửa câu hỏi")
                                Button {
                                    WordwayHaptics.selection(enabled: hapticsEnabled)
                                    followUpDraft = q
                                    isEditingFollowUpText = true
                                } label: {
                                    HStack(spacing: 4) {
                                        WordwayIcon(glyph: .edit, tint: WordwayColors.inkOnDark, size: 12)
                                        Text("Sửa câu hỏi")
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.inkOnDark)
                                    }
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(Capsule())
                                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
                                }
                                .buttonStyle(.plain)
                            }
                        }
                    }

                    let isThinkingBeforeCard = askState.isThinkingBeforeCard

                    if let fallbackNotice = askState.runtimeFallbackNoticeVi {
                        WordwayNoticeBanner(text: fallbackNotice)
                    }

                    if let notice = askState.statusNoticeVi {
                        WordwayNoticeBanner(text: notice)
                    }

                    if !askState.segments.isEmpty {
                        inlineBilingualBubble(
                            segments: askState.segments,
                            response: askState.completedResponse,
                            isStreaming: askState.isStreaming
                        )
                    }

                    if isThinkingBeforeCard {
                        thinkingStageBanner(
                            detected: askState.detectedObject,
                            stickerUri: askState.stickerPhotoUri
                        )
                    } else if let candidate = activeCandidate {
                        vocabFoundCompactCard(
                            candidate: candidate,
                            allCandidates: candidates,
                            selectedIndex: safeIndex
                        )
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                    }
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 12)
            }

            // Follow-up bar (bottom nav bar is hidden during result overlay!)
            if !askState.isThinkingBeforeCard {
                if isEditingFollowUpText {
                    HStack(spacing: 10) {
                        Button {
                            isEditingFollowUpText = false
                            followUpDraft = ""
                        } label: {
                            WordwayIcon(glyph: .close, tint: WordwayColors.inkSecondary, size: 15)
                                .frame(width: 40, height: 40)
                                .background(WordwayColors.surfaceMuted)
                                .clipShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Đóng sửa câu hỏi")

                        TextField("Sửa hoặc hỏi thêm về ảnh này...", text: $followUpDraft, axis: .vertical)
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .tint(WordwayColors.actionOrangePrimary)
                            .lineLimit(1...3)
                            .submitLabel(.send)
                            .onSubmit(submitFollowUpTextAsk)

                        let canSendFollowUp = !followUpDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        Button(action: submitFollowUpTextAsk) {
                            WordwayIcon(
                                glyph: .forward,
                                tint: canSendFollowUp ? WordwayColors.inkOnDark : WordwayColors.inkTertiary,
                                size: 17
                            )
                            .frame(width: 44, height: 44)
                            .background(canSendFollowUp ? WordwayColors.actionOrangePrimary : WordwayColors.surfaceMuted)
                            .clipShape(Circle())
                        }
                        .buttonStyle(.plain)
                        .disabled(!canSendFollowUp)
                        .accessibilityLabel("Gửi câu hỏi tiếp")
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(WordwayColors.surfaceElevated)
                    .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 22, style: .continuous)
                            .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                    )
                    .padding(.horizontal, 16)
                    .padding(.bottom, 18)
                } else {
                    HStack(spacing: 10) {
                        Button { triggerTapToSpeak(isFollowUp: true, showLive: showLive) } label: {
                            HStack(spacing: 6) {
                                WordwayIcon(glyph: .mic, tint: WordwayColors.inkOnDark, size: 16)
                                Text(isListeningAny ? "Đang nghe..." : "Hỏi tiếp")
                                    .font(WordwayFonts.labelButton)
                                    .foregroundColor(WordwayColors.inkOnDark)
                            }
                            .padding(.horizontal, 16)
                            .padding(.vertical, 12)
                            .background(isListeningAny ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangePrimary)
                            .clipShape(Capsule())
                        }
                        .buttonStyle(.plain)

                        Button {
                            WordwayHaptics.selection(enabled: hapticsEnabled)
                            followUpDraft = ""
                            isEditingFollowUpText = true
                        } label: {
                            WordwayIcon(glyph: .keyboard, tint: WordwayColors.inkOnDark, size: 18)
                                .frame(width: 44, height: 44)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(Circle())
                                .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Nhập câu hỏi tiếp")

                        Spacer()

                        Button(action: resetToLiveCamera) {
                            HStack(spacing: 6) {
                                WordwayIcon(glyph: .camera, tint: WordwayColors.inkPrimary, size: 15)
                                Text("Hỏi vật khác")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkPrimary)
                            }
                            .padding(.horizontal, 14)
                            .padding(.vertical, 11)
                            .background(WordwayColors.heroPeachBg)
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(WordwayColors.brandTangerine, lineWidth: 1.5))
                        }
                        .buttonStyle(.plain)
                    }
                    .padding(.horizontal, 16)
                    .padding(.bottom, 22)
                }
            } else {
                Spacer().frame(height: 24)
            }
        }
    }

    /// Unified Light Tactile Crisp bilingual response card (high contrast matching Android & UI kit).
    @ViewBuilder
    private func inlineBilingualBubble(
        segments: [ResponseSegment],
        response: Response?,
        isStreaming: Bool = false
    ) -> some View {
        WordwayCard(
            cornerRadius: 22,
            padding: 16,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderCrisp,
            showBottomLip: true,
            lipColor: WordwayColors.lipNeutral,
            lipDepth: 3
        ) {
            let baseText = segments.reduce(Text("")) { acc, seg in
                let isTarget = seg.lang != LanguageCode.vi
                let prefix = acc == Text("") ? Text("") : Text(" ")
                let styled = isTarget
                    ? Text(seg.text).font(WordwayFonts.titleMedium).foregroundColor(WordwayColors.actionOrangePrimary)
                    : Text(seg.text).font(WordwayFonts.bodyLarge).foregroundColor(WordwayColors.inkPrimary)
                return acc + prefix + styled
            }
            let renderedText = isStreaming
                ? baseText + Text(" ▍").font(WordwayFonts.titleMedium).foregroundColor(WordwayColors.actionOrangePrimary)
                : baseText
            renderedText
                .lineSpacing(4)
                .frame(maxWidth: .infinity, alignment: .leading)

            if let resp = response {
                HStack(spacing: 8) {
                    Button { store.core.ask.replayResponse(slow: false) } label: {
                        HStack(spacing: 5) {
                            WordwayIcon(glyph: .speaker, tint: WordwayColors.inkPrimary, size: 14)
                            Text("Nghe")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkPrimary)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(WordwayColors.brandTangerine)
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)

                    Button { store.core.ask.replayResponse(slow: true) } label: {
                        Text("Nghe chậm 0.75x")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 7)
                            .background(WordwayColors.surfaceTonal)
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(WordwayColors.borderTonal, lineWidth: 1))
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    if let followUp = resp.followUpSuggestion, !followUp.isEmpty {
                        Button {
                            submitPointAndSpeakAsk(question: followUp, keepCurrentFrame: true)
                        } label: {
                            Text("Gợi ý hỏi tiếp →")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.actionOrangePrimary)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func thinkingStageBanner(
        detected: DetectedObjectPreview?,
        stickerUri: String?
    ) -> some View {
        HStack(spacing: 14) {
            ZStack {
                Circle()
                    .fill(
                        RadialGradient(
                            colors: [
                                WordwayColors.brandTangerine.opacity(0.32),
                                WordwayColors.actionGreenPrimary.opacity(0.14),
                                .clear
                            ],
                            center: .center,
                            startRadius: 4,
                            endRadius: 34
                        )
                    )
                    .frame(width: 66, height: 66)
                    .scaleEffect(thinkingPulse ? 1.08 : 0.94)

                AskAsyncLocalImage(uriString: stickerUri) { image in
                    image
                        .resizable()
                        .scaledToFit()
                        .frame(width: 64, height: 64)
                        .offset(y: thinkingPulse ? -4 : 4)
                } placeholder: {
                    WordwayMascotView(pose: .thinking, height: 58, animated: true, showShadow: false, showSparkles: true)
                }
            }
            .frame(width: 72, height: 72)

            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 6) {
                    let headingText: String = {
                        if let detected {
                            return "Đã nhận diện \(detected.term)"
                        }
                        return "Đang suy luận"
                    }()
                    Text(headingText)
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .lineLimit(1)
                    HStack(spacing: 4) {
                        ForEach(0..<3, id: \.self) { idx in
                            Circle()
                                .fill(WordwayColors.actionOrangePrimary.opacity(thinkingPulse ? (idx == 1 ? 1.0 : 0.45) : (idx == 1 ? 0.45 : 1.0)))
                                .frame(width: 6, height: 6)
                                .offset(y: thinkingPulse ? (idx % 2 == 0 ? -2 : 2) : (idx % 2 == 0 ? 2 : -2))
                        }
                    }
                }
                let subtitleText: String = {
                    if let detected {
                        return "Đang tạo thẻ từ vựng cho “\(detected.senseVi)”..."
                    }
                    if stickerUri != nil {
                        return "Đã tách nhãn dán vật thể · Đang phân tích song ngữ..."
                    }
                    return "Đang tách nhãn dán vật thể và phân tích..."
                }()
                Text(subtitleText)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .lineLimit(2)
            }

            Spacer(minLength: 4)

            Button(action: resetToLiveCamera) {
                WordwayIcon(glyph: .close, tint: WordwayColors.inkSecondary, size: 15)
                    .frame(width: 44, height: 44)
                    .background(WordwayColors.surfaceMuted)
                    .clipShape(Circle())
                    .overlay(Circle().stroke(WordwayColors.borderCrisp, lineWidth: 1))
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Hủy và quay lại camera")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(WordwayColors.surfaceElevated)
        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 24, style: .continuous)
                .stroke(WordwayColors.brandTangerine, lineWidth: 1.8)
        )
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeInOut(duration: 1.1).repeatForever(autoreverses: true)) {
                thinkingPulse = true
            }
        }
        .onDisappear {
            thinkingPulse = false
        }
    }

    @ViewBuilder
    private func vocabFoundCompactCard(
        candidate: CardCandidate,
        allCandidates: [CardCandidate],
        selectedIndex: Int
    ) -> some View {
        let displayPhotoUri = askState.activeCardPhotoUri ?? store.selectedPhotoUri
        let isSaved = askState.savedCardIdsByTerm[candidate.term] != nil

        WordwayCard(cornerRadius: 24, padding: 16, showBottomLip: true) {
            HStack {
                WordwayPillTag(
                    text: "Từ vựng phát hiện",
                    background: WordwayColors.heroPeachBg,
                    foreground: WordwayColors.actionOrangeInk
                )
                Spacer()
                WordwayPillTag(
                    text: "\(WordwayDisplayLabels.shared.partOfSpeechVi(partOfSpeech: candidate.partOfSpeech)) · \(candidate.difficulty.name)"
                )
            }

            if allCandidates.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        ForEach(Array(allCandidates.enumerated()), id: \.offset) { idx, item in
                            WordwayTonalChip(text: item.term, selected: idx == selectedIndex) {
                                store.core.ask.selectCandidate(index: Int32(idx))
                            }
                        }
                    }
                }
            }

            HStack(spacing: 14) {
                ZStack(alignment: .bottomTrailing) {
                    circularObjectThumbnail(photoUri: displayPhotoUri, label: candidate.term)

                    Button {
                        WordwayHaptics.selection(enabled: hapticsEnabled)
                        showCropSheet = true
                    } label: {
                        ZStack {
                            Color.clear.frame(width: 44, height: 44)
                            WordwayIcon(glyph: .edit, tint: WordwayColors.inkOnDark, size: 13)
                                .frame(width: 28, height: 28)
                                .background(WordwayColors.actionOrangePrimary)
                                .clipShape(Circle())
                                .overlay(Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 2))
                        }
                        .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Căn chỉnh ảnh vật thể")
                    .offset(x: 8, y: 8)
                }

                VStack(alignment: .leading, spacing: 3) {
                    Text(candidate.term)
                        .font(WordwayFonts.headlineSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    if !candidate.phonetic.isEmpty {
                        Text(candidate.phonetic)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkTertiary)
                    }
                    Text(candidate.sense)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.actionOrangeInk)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                Button {
                    let lang = LanguageCode.companion.fromIsoCode(isoCode: candidate.targetLanguage.isoCode)
                    store.core.ask.speakText(text: candidate.term, language: lang, slow: false)
                } label: {
                    WordwayIcon(glyph: .speaker, tint: WordwayColors.actionOrangePrimary, size: 18)
                        .frame(width: 44, height: 44)
                        .background(WordwayColors.heroPeachBg)
                        .clipShape(Circle())
                        .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1.5))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Nghe phát âm")
            }

            VStack(alignment: .leading, spacing: 3) {
                Text(candidate.example.target)
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                Text(candidate.example.native)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(WordwayColors.canvasCream)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1))

            WordwayPrimaryButton(
                text: isSaved ? "Đã lưu vào Bộ thẻ" : "Lưu vào Bộ thẻ",
                icon: .check,
                tone: .success,
                compact: true,
                enabled: !isSaved
            ) {
                _ = store.core.ask.saveCandidate(
                    candidate: candidate,
                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared,
                    photoUriOverride: displayPhotoUri
                )
            }
        }
    }

    @ViewBuilder
    private func circularObjectThumbnail(photoUri: String?, label: String) -> some View {
        let isSticker = IosMagicTouchStickerProcessor.isStickerPhotoUri(photoUri)
        AskAsyncLocalImage(uriString: photoUri) { image in
            if isSticker {
                ZStack {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(WordwayColors.heroPeachBg)
                    image
                        .resizable()
                        .scaledToFit()
                        .padding(4)
                }
                .frame(width: 78, height: 78)
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                )
            } else {
                image
                    .resizable()
                    .scaledToFill()
                    .frame(width: 74, height: 74)
                    .clipShape(Circle())
                    .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
            }
        } placeholder: {
            WordwayPhotoVisual(photoUri: photoUri, label: label, height: 74, cornerRadius: 37)
                .frame(width: 74, height: 74)
                .clipShape(Circle())
                .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
        }
    }

    // MARK: - Auxiliary Sheets (Persona & Scenarios)

    @ViewBuilder
    private func personaPickerSheet() -> some View {
        let currentPersona = store.learnerState.learner.persona
        let personas: [Persona] = [.buddy, .coach, .traveler]
        WordwayBottomSheetOverlay(
            title: "Phong cách giải thích",
            subtitle: "Chọn giọng điệu phù hợp khi Wordway giải thích từ vựng",
            badgePose: .thinking,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { showPersonaSheet = false }
        ) {
            ForEach(personas, id: \.name) { persona in
                let selected = persona == currentPersona
                Button {
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    store.setPersona(persona)
                    showPersonaSheet = false
                } label: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            Text(persona.displayNameVi)
                                .font(WordwayFonts.titleSmall)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(persona.descriptionVi)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        if selected {
                            WordwayIcon(glyph: .check, tint: WordwayColors.actionGreenPrimary, size: 18)
                        }
                    }
                    .padding(14)
                    .background(selected ? WordwayColors.heroPeachBg : WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .stroke(selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp, lineWidth: selected ? 2 : 1.5)
                    )
                }
                .buttonStyle(.plain)
            }
        } footerContent: {
            EmptyView()
        }
    }

    @ViewBuilder
    private func scenariosBottomSheet() -> some View {
        WordwayBottomSheetOverlay(
            title: "Hội thoại tình huống",
            subtitle: "12 kịch bản thực tế không cần ảnh để luyện nói",
            badgePose: .mic,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { showScenarioSheet = false }
        ) {
            ForEach(store.core.ask.curatedScenarios(), id: \.code) { scenario in
                let isCurrent = askState.activeScenario?.code == scenario.code
                Button {
                    _ = store.core.ask.startScenario(scenarioCode: scenario.code)
                    showScenarioSheet = false
                    submitPointAndSpeakAsk(question: scenario.starterQuestionVi, keepCurrentFrame: false)
                } label: {
                    HStack(spacing: 12) {
                        ZStack {
                            Circle()
                                .fill(isCurrent ? WordwayColors.actionOrangePrimary : WordwayColors.surfaceElevated)
                                .frame(width: 40, height: 40)
                                .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1))
                            WordwayIcon(
                                glyph: isCurrent ? .check : .scenarios,
                                tint: isCurrent ? WordwayColors.inkOnDark : WordwayColors.actionOrangePrimary,
                                size: 18
                            )
                        }
                        VStack(alignment: .leading, spacing: 3) {
                            Text(scenario.titleVi)
                                .font(WordwayFonts.titleSmall)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(scenario.objectiveVi)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                                .lineLimit(2)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        WordwayPillTag(
                            text: "\(scenario.maxTurns) lượt",
                            background: WordwayColors.surfaceElevated,
                            foreground: WordwayColors.inkSecondary
                        )
                    }
                    .padding(14)
                    .background(isCurrent ? WordwayColors.heroPeachBg : WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .stroke(isCurrent ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp, lineWidth: isCurrent ? 2 : 1.5)
                    )
                }
                .buttonStyle(.plain)
            }
        } footerContent: {
            if askState.activeScenario != nil {
                VStack(spacing: 0) {
                    WordwayDivider()
                    WordwaySecondaryButton(text: "Kết thúc tình huống hiện tại", compact: true) {
                        _ = store.core.ask.endScenario()
                        showScenarioSheet = false
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 14)
                }
            }
        }
    }

    @ViewBuilder
    private func cloudFallbackOnboardingButton() -> some View {
        if store.endpointConfig.isCloudEnabled {
            WordwaySecondaryButton(text: "Dùng ngay bằng AI đám mây", compact: true) {
                if store.learnerState.isCloudConsentActive {
                    switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.cloud)) {
                    case .succeeded:
                        break
                    case .failed(let failed):
                        store.lastErrorMessage = failed.messageVi
                    }
                } else {
                    showCloudConsentDialog = true
                }
            }
        }
    }

    @ViewBuilder
    private func firstRunOfflineModelOnboardingCard() -> some View {
        Group {
            switch onEnum(of: store.modelPacksState.offlineSetupBanner) {
            case .hidden:
                EmptyView()
            case .needsDownload(let banner):
                let totalBytes = max(1, banner.totalBytes)
                let sizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: totalBytes)
                let progress = min(1.0, max(0.0, Double(banner.downloadedBytes) / Double(totalBytes)))
                let percent = min(100, max(0, Int((progress * 100.0).rounded())))
                let ctaLabel: String = {
                    if banner.isResume { return "Tiếp tục tải gói AI" }
                    if banner.errorMessageVi != nil { return "Thử tải lại gói AI" }
                    return "Tải gói AI ngoại tuyến (~\(sizeLabel))"
                }()

                let friendlyPackTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: banner.packId)
                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: false, showShadow: false)
                    Text("Tải gói AI để học ngoại tuyến")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text("Tải \(friendlyPackTitle) (~\(sizeLabel) qua Wi-Fi) một lần để chỉ camera hỏi từ mọi lúc không cần mạng.")
                        .font(WordwayFonts.bodySmall)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    if banner.downloadedBytes > 0 {
                        WordwayProgressBar(
                            progress: progress,
                            fillColor: WordwayColors.actionOrangePrimary
                        )
                        let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.downloadedBytes)
                        Text("\(downloadedLabel) / \(sizeLabel) (\(percent)%)")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                    }

                    if let err = banner.errorMessageVi, !err.isEmpty {
                        Text(err)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.dangerInk)
                            .multilineTextAlignment(.center)
                    }

                    WordwayPrimaryButton(text: ctaLabel, tone: .tangerine, compact: true) {
                        _ = store.core.modelPacks.downloadPack(
                            packId: banner.packId,
                            allowCellularOverride: nil
                        )
                    }

                    cloudFallbackOnboardingButton()

                    WordwayGhostButton(text: "Quản lý gói AI trong Cài đặt") {
                        onOpenSettings()
                    }
                }
            case .downloading(let banner):
                let etaRaw = WordwayDisplayLabels.shared.formatEtaVi(etaSeconds: banner.etaSeconds)
                let etaSuffix = etaRaw.isEmpty ? "" : " · còn \(etaRaw)"
                let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.downloadedBytes)
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.totalBytes)
                let speedLabel = WordwayDisplayLabels.shared.formatTransferSpeedVi(bytesPerSecond: banner.speedBytesPerSec)

                let friendlyPackTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: banner.packId)
                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: false, showShadow: false)
                    Text("Đang tải gói AI ngoại tuyến")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text(friendlyPackTitle)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(banner.progressFraction))),
                        fillColor: WordwayColors.actionOrangePrimary
                    )
                    Text("\(banner.percent)% · \(downloadedLabel) / \(totalLabel) · \(speedLabel)\(etaSuffix)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    WordwaySecondaryButton(text: "Tạm dừng tải", compact: true) {
                        _ = store.core.modelPacks.pauseDownload(packId: banner.packId)
                    }

                    cloudFallbackOnboardingButton()

                    WordwayGhostButton(text: "Quản lý gói AI trong Cài đặt") {
                        onOpenSettings()
                    }
                }
            case .verifying(let banner):
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: banner.totalBytes)
                let friendlyPackTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: banner.packId)
                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: false, showShadow: false)
                    Text("Đang xác minh gói AI")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text(friendlyPackTitle)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    WordwayProgressBar(
                        progress: 1.0,
                        fillColor: WordwayColors.actionGreenPrimary
                    )
                    Text("Đang kiểm tra toàn vẹn tệp tải về (\(totalLabel))...")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.pamGoodInk)
                        .multilineTextAlignment(.center)

                    WordwaySecondaryButton(text: "Tạm dừng tải", compact: true) {
                        _ = store.core.modelPacks.pauseDownload(packId: banner.packId)
                    }

                    WordwayGhostButton(text: "Quản lý gói AI trong Cài đặt") {
                        onOpenSettings()
                    }
                }
            }
        }
    }

    @ViewBuilder
    private func onboardingCardContainer<Content: View>(@ViewBuilder content: () -> Content) -> some View {
        VStack {
            Spacer()
            VStack(spacing: 10) {
                content()
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 16)
            .background(WordwayColors.surfaceElevated.opacity(0.96))
            .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 24, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 2)
            )
            .padding(.horizontal, 20)
            Spacer()
        }
        .padding(.bottom, 100)
    }
}

private struct AskAsyncLocalImage<Content: View, Placeholder: View>: View {
    let uriString: String?
    @ViewBuilder let content: (Image) -> Content
    @ViewBuilder let placeholder: () -> Placeholder

    #if canImport(UIKit)
    @State private var loaded: UIImage? = nil
    #endif

    var body: some View {
        Group {
            #if canImport(UIKit)
            if let img = loaded ?? IosAsyncImageCache.shared.cachedImage(uriString: uriString) {
                content(Image(uiImage: img))
            } else {
                placeholder()
            }
            #else
            placeholder()
            #endif
        }
        #if canImport(UIKit)
        .task(id: uriString) {
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: uriString) {
                loaded = cached
                return
            }
            loaded = await IosAsyncImageCache.shared.loadImage(uriString: uriString)
        }
        #endif
    }
}
