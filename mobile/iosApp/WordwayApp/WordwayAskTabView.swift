import PhotosUI
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

/// Unified Point & Speak camera stage.
struct AskTabView: View {
    var store: WordwayStore
    @ObservedObject var cameraController: IosCameraController
    @ObservedObject var audioRecorder: IosAudioRecorderAdapter
    @ObservedObject var speechRecognizer: IosSpeechRecognizerAdapter
    var onOpenSettings: () -> Void = {}
    var onDarkStageChanged: (Bool) -> Void = { _ in }
    var onResultsSheetOpenChanged: (Bool) -> Void = { _ in }
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var useLiveViewfinder: Bool = true
    @State private var thinkingPulse: Bool = false
    @State private var isRecordingAudioFallback: Bool = false
    @State private var flashActive: Bool = false
    @State private var showKeyboardSheet: Bool = false
    @State private var showScenarioSheet: Bool = false
    @State private var showPersonaSheet: Bool = false
    @State private var showCropSheet: Bool = false
    @State private var showCloudConsentDialog: Bool = false
    @State private var pickedPhotoItem: PhotosPickerItem? = nil
    @State private var keyboardDraft: String = ""

    private var askState: AskSessionState { store.askState }
    private var showResultOverlay: Bool { askState.showResultOverlay }

    private var isListeningAny: Bool {
        speechRecognizer.isListening || isRecordingAudioFallback
    }

    private var activeVoiceLevel: Float {
        speechRecognizer.isListening ? speechRecognizer.normalizedRmsLevel : audioRecorder.normalizedLevel
    }

    private var targetLanguageName: String {
        let lang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        return WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang)
    }

    private func autoCropObjectPhoto(from rawPhotoUri: String?) -> String? {
        guard let rawPhotoUri, !rawPhotoUri.isEmpty else { return nil }
        #if canImport(UIKit)
        guard !rawPhotoUri.hasPrefix("demo://") else { return rawPhotoUri }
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
               batterySaver: store.learnerState.learner.batterySaver
           ) {
            return cropped.absoluteString
        }
        #endif
        return rawPhotoUri
    }

    private func submitPointAndSpeakAsk(
        question: String? = nil,
        capturedPhotoUri: String? = nil,
        audioUri: String? = nil,
        keepCurrentFrame: Bool = false
    ) {
        let cleaned = question?.trimmingCharacters(in: .whitespacesAndNewlines)
        let effectiveQuestion = (cleaned?.isEmpty == false) ? cleaned : nil
        if keepCurrentFrame {
            store.core.ask.askFollowUp(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                includePhoto: askState.activeScenarioSession == nil
            )
            return
        }
        let rawUri = capturedPhotoUri ?? store.selectedPhotoUri
        if let rawUri {
            store.selectedPhotoUri = rawUri
            let cropped = autoCropObjectPhoto(from: rawUri)
            store.core.ask.askPhoto(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                rawPhotoUri: rawUri,
                croppedPhotoUri: cropped,
                includePhoto: askState.activeScenarioSession == nil
            )
        } else {
            store.core.ask.askPhoto(
                questionText: effectiveQuestion,
                audioUri: audioUri,
                rawPhotoUri: nil,
                croppedPhotoUri: nil,
                includePhoto: askState.activeScenarioSession == nil
            )
        }
    }

    private func captureFrameIfLive(completion: @escaping (String?) -> Void) {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        guard showLive else {
            completion(store.selectedPhotoUri)
            return
        }
        flashActive = true
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.14) { flashActive = false }
        Task {
            let uri = await cameraController.capturePhoto(batterySaver: store.learnerState.learner.batterySaver)
            completion(uri ?? store.selectedPhotoUri)
        }
    }

    private func triggerSilentShutter() {
        guard !askState.isStreaming && !cameraController.isCapturing else { return }
        WordwayHaptics.impact(.medium)
        captureFrameIfLive { capturedUri in
            submitPointAndSpeakAsk(
                question: nil,
                capturedPhotoUri: capturedUri,
                audioUri: nil,
                keepCurrentFrame: false
            )
        }
    }

    private func triggerTapToSpeak(isFollowUp: Bool) {
        guard !askState.isStreaming else { return }
        WordwayHaptics.impact(.medium)

        if speechRecognizer.isListening {
            speechRecognizer.stopListening()
            return
        }

        if isRecordingAudioFallback {
            isRecordingAudioFallback = false
            let rec = audioRecorder.stopRecording()
            finishVoiceTurn(
                transcript: nil,
                audioUri: rec.audioUri,
                isFollowUp: isFollowUp
            )
            return
        }

        // Capture frame before/during dictation if pointing at a new object
        let beginVoiceCapture: (String?) -> Void = { frameUri in
            let startedAsr = speechRecognizer.startListening(localeIdentifier: "vi-VN") { result in
                if let transcript = result.transcript, !transcript.isEmpty {
                    submitPointAndSpeakAsk(
                        question: transcript,
                        capturedPhotoUri: frameUri,
                        audioUri: nil,
                        keepCurrentFrame: isFollowUp
                    )
                } else if result.shouldFallbackToAudioCapture {
                    startAudioFallbackCapture(frameUri: frameUri, isFollowUp: isFollowUp)
                } else {
                    submitPointAndSpeakAsk(
                        question: nil,
                        capturedPhotoUri: frameUri,
                        audioUri: nil,
                        keepCurrentFrame: isFollowUp
                    )
                }
            }
            if !startedAsr {
                startAudioFallbackCapture(frameUri: frameUri, isFollowUp: isFollowUp)
            }
        }

        if isFollowUp {
            beginVoiceCapture(askState.rawPhotoUri)
        } else {
            captureFrameIfLive(completion: beginVoiceCapture)
        }
    }

    private func startAudioFallbackCapture(frameUri: String?, isFollowUp: Bool) {
        let startedMic = audioRecorder.startRecording()
        isRecordingAudioFallback = true
        let waitSec = startedMic ? 3.2 : 0.85
        DispatchQueue.main.asyncAfter(deadline: .now() + waitSec) {
            if isRecordingAudioFallback && !askState.isStreaming {
                isRecordingAudioFallback = false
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

    private func resetToLiveCamera() {
        WordwayHaptics.selection()
        speechRecognizer.cancel()
        audioRecorder.cancelAndRelease()
        isRecordingAudioFallback = false
        store.core.ask.resetToViewfinder()
        if useLiveViewfinder && cameraController.availability == .liveReady {
            cameraController.startSession()
        }
    }

    #if canImport(UIKit)
    private func loadLocalImage(_ uriString: String?) -> UIImage? {
        guard let uriString, !uriString.isEmpty, !uriString.hasPrefix("demo://") else { return nil }
        if let url = URL(string: uriString), url.isFileURL {
            return UIImage(contentsOfFile: url.path)
        }
        if FileManager.default.fileExists(atPath: uriString) {
            return UIImage(contentsOfFile: uriString)
        }
        return nil
    }
    #endif

    var body: some View {
        let showLive = !showResultOverlay && cameraController.availability == .liveReady && useLiveViewfinder
        let anyModal =
            showKeyboardSheet || showScenarioSheet || showPersonaSheet || showCropSheet || showCloudConsentDialog
        let needsOfflineCoreSetup =
            store.learnerState.processingMode == ProcessingMode.offline && !store.askState.isOfflineCoreReady

        ZStack(alignment: .top) {
            // 1. Live viewfinder or frozen frame background
            cameraBackdrop(showLive: showLive)

            // 2. Viewfinder reticle OR First-Run Offline Model Onboarding Card
            if !showResultOverlay {
                if needsOfflineCoreSetup {
                    firstRunOfflineModelOnboardingCard()
                } else {
                    viewfinderReticle(showLive: showLive)
                }
            }

            // 3. Top bar: Offline/Cloud + 1-tap Persona + Track badge
            topOverlayBar()

            // 4. Main bottom area: either Live Point & Speak dock OR Floating Result Overlay
            if showResultOverlay {
                resultOverlayLayer()
            } else {
                pointAndSpeakControlDock(showLive: showLive)
            }

            // 5. Capture flash
            if flashActive {
                Color.white.opacity(0.32).ignoresSafeArea()
            }

            // 6. Sheets
            if showKeyboardSheet {
                keyboardAskSheet()
            }
            if showScenarioSheet {
                scenariosBottomSheet()
            }
            if showPersonaSheet {
                personaPickerSheet()
            }
            if showCropSheet, let srcUri = askState.rawPhotoUri ?? store.selectedPhotoUri {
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
                WordwayDialogOverlay(
                    title: "Bật xử lý AI đám mây?",
                    message: "Ảnh đã nén và câu hỏi được gửi tạm tới máy chủ Wordway để trả lời nhanh hơn, không lưu lại lịch sử ảnh của bạn.",
                    confirmText: "Đồng ý bật",
                    confirmTone: .burntOrange,
                    dismissText: "Giữ ngoại tuyến",
                    headerTint: WordwayColors.heroPeachBg,
                    highlightNote: "Ảnh xóa ngay sau khi xử lý · Có thể đổi lại bất kỳ lúc nào",
                    onConfirm: {
                        _ = store.core.learner.recordConsent(
                            type: ConsentType.cloudProcessing,
                            decision: ConsentDecision.granted,
                            policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
                        )
                        switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.cloud)) {
                        case .succeeded:
                            break
                        case .failed(let failed):
                            store.lastErrorMessage = failed.messageVi
                        }
                        showCloudConsentDialog = false
                    },
                    onDismiss: { showCloudConsentDialog = false }
                )
            }
        }
        .alert(
            "Từ '\(askState.pendingDuplicate?.existingTerm ?? "")' đã có trong Bộ thẻ",
            isPresented: Binding(
                get: { askState.pendingDuplicate != nil },
                set: { if !$0 { store.core.ask.dismissPendingDuplicate() } }
            )
        ) {
            Button("Tạo thẻ nghĩa mới") {
                _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: true)
            }
            Button("Gộp vào thẻ cũ") {
                _ = store.core.ask.resolvePendingDuplicate(createSeparateSense: false)
            }
            Button("Hủy", role: .cancel) {
                store.core.ask.dismissPendingDuplicate()
            }
        } message: {
            if let dup = askState.pendingDuplicate {
                Text("Thẻ hiện có mang nghĩa '\(dup.existingSense)'. Bạn muốn tạo thẻ riêng cho nghĩa '\(dup.candidate.sense)' hay gộp ảnh vào thẻ cũ?")
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(WordwayColors.cameraDark)
        .onAppear {
            onDarkStageChanged(true)
            cameraController.refreshAvailability()
            audioRecorder.refreshAvailability()
            speechRecognizer.refreshAvailability()
            if useLiveViewfinder {
                cameraController.startSession()
            }
        }
        .onDisappear {
            cameraController.stopSession()
            speechRecognizer.cancel()
            audioRecorder.cancelAndRelease()
        }
        .onChange(of: showResultOverlay) { next in
            onResultsSheetOpenChanged(next)
        }
        .onChange(of: anyModal) { next in
            onSheetPresentedChanged(next)
        }
        .onChange(of: pickedPhotoItem) { newItem in
            guard let newItem else { return }
            Task {
                var loaded = false
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    #if canImport(UIKit)
                    if let uiImage = UIImage(data: data),
                       let savedUrl = IosPhotoCompressor.compressAndStripExif(
                           image: uiImage,
                           batterySaver: store.learnerState.learner.batterySaver
                       ) {
                        loaded = true
                        await MainActor.run {
                            _ = store.core.ask.endScenario()
                            useLiveViewfinder = false
                            let uri = savedUrl.absoluteString
                            store.selectedPhotoUri = uri
                            let cropped = autoCropObjectPhoto(from: uri)
                            store.core.ask.attachCapturedPhoto(
                                rawPhotoUri: uri,
                                croppedPhotoUri: cropped,
                                tapNormalizedX: 0.5,
                                tapNormalizedY: 0.5,
                                triggerCutout: true
                            )
                        }
                    }
                    #endif
                }
                await MainActor.run {
                    if !loaded {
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
            #if canImport(UIKit)
            if let img = loadLocalImage(askState.rawPhotoUri ?? store.selectedPhotoUri) {
                Image(uiImage: img)
                    .resizable()
                    .scaledToFill()
                    .ignoresSafeArea()
            } else {
                RadialGradient(
                    colors: [Color(hex: 0x2B2019), Color(hex: 0x1A1410), WordwayColors.cameraDark],
                    center: UnitPoint(x: 0.5, y: 0.42),
                    startRadius: 20,
                    endRadius: 340
                )
                .ignoresSafeArea()
            }
            #else
            RadialGradient(
                colors: [Color(hex: 0x2B2019), Color(hex: 0x1A1410), WordwayColors.cameraDark],
                center: UnitPoint(x: 0.5, y: 0.42),
                startRadius: 20,
                endRadius: 340
            )
            .ignoresSafeArea()
            #endif
        }

        // Top & bottom contrast scrims
        VStack(spacing: 0) {
            LinearGradient(
                colors: [WordwayColors.cameraDark.opacity(0.76), .clear],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: 150)
            Spacer()
            LinearGradient(
                colors: [.clear, WordwayColors.cameraDark.opacity(showResultOverlay ? 0.92 : 0.86)],
                startPoint: .top,
                endPoint: .bottom
            )
            .frame(height: showResultOverlay ? 420 : 300)
        }
        .ignoresSafeArea()
    }

    @ViewBuilder
    private func topOverlayBar() -> some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                let isOffline = store.learnerState.processingMode == ProcessingMode.offline
                let modeLabel = isOffline ? "Ngoại tuyến" : "Đám mây"
                Button(action: onOpenSettings) {
                    HStack(spacing: 6) {
                        Circle()
                            .fill(isOffline ? WordwayColors.brandGreen : WordwayColors.brandTangerine)
                            .frame(width: 8, height: 8)
                        Text(modeLabel)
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

                // Persona picker pill
                let currentPersona = store.learnerState.learner.persona
                Button {
                    WordwayHaptics.selection()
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

                if !showLive {
                    VStack(spacing: 10) {
                        WordwayMascotView(pose: .camera, height: 84, animated: true, showShadow: false)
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
                                cameraController.requestPermission()
                            } label: {
                                Text("Bật camera thật")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .padding(.horizontal, 14)
                                    .padding(.vertical, 7)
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

    @ViewBuilder
    private func pointAndSpeakControlDock(showLive: Bool) -> some View {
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
                        speechRecognizer.partialTranscript.isEmpty
                            ? "Đang lắng nghe... hãy hỏi về vật trước mặt"
                            : speechRecognizer.partialTranscript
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
            } else {
                Text("Hướng vào vật thể rồi chạm Micro để hỏi, hoặc chụp nhanh")
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.84))
                    .padding(.horizontal, 14)
                    .padding(.vertical, 6)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
            }

            // Return to live camera pill when viewing a gallery photo
            if !showLive && cameraController.availability == .liveReady {
                Button {
                    useLiveViewfinder = true
                    cameraController.startSession()
                } label: {
                    Text("Quay lại camera trực tiếp")
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .padding(.horizontal, 14)
                        .padding(.vertical, 7)
                        .background(WordwayColors.brandTangerine)
                        .clipShape(Capsule())
                }
                .buttonStyle(.plain)
            }

            // Main unified Point & Speak control dock (aligned with Android: Ảnh · Tình huống · Mic · Chụp · Gõ)
            HStack(spacing: 16) {
                PhotosPicker(selection: $pickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                    VStack(spacing: 4) {
                        ZStack {
                            Circle()
                                .fill(WordwayColors.cameraGlass)
                                .frame(width: 48, height: 48)
                                .overlay(
                                    Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2)
                                )
                            WordwayIcon(glyph: .photo, tint: WordwayColors.inkOnDark, size: 20)
                        }
                        Text("Ảnh")
                            .font(WordwayFonts.labelNav)
                            .foregroundColor(WordwayColors.inkOnDark)
                    }
                }
                .buttonStyle(.plain)

                dockSecondaryButton(
                    glyph: .scenarios,
                    label: "Tình huống",
                    highlighted: askState.activeScenario != nil
                ) {
                    showScenarioSheet = true
                }

                // Hero Tap-to-Speak Mic button
                VStack(spacing: 4) {
                    Button { triggerTapToSpeak(isFollowUp: false) } label: {
                        ZStack {
                            Circle()
                                .fill(isListeningAny ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangePrimary)
                                .frame(width: 74, height: 74)
                                .overlay(Circle().stroke(Color.white, lineWidth: 3))
                            WordwayIcon(glyph: .mic, tint: WordwayColors.inkOnDark, size: 30)
                        }
                    }
                    .buttonStyle(.plain)
                    Text(isListeningAny ? "Đang nghe" : "Chạm nói")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkOnDark)
                }

                dockSecondaryButton(glyph: .camera, label: "Chụp") {
                    triggerSilentShutter()
                }

                dockSecondaryButton(glyph: .keyboard, label: "Gõ") {
                    showKeyboardSheet = true
                }
            }
            .padding(.horizontal, 12)
        }
        .padding(.bottom, 102)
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
                .frame(width: 48, height: 48)
                .background(highlighted ? WordwayColors.brandTangerine : WordwayColors.cameraGlass)
                .clipShape(Circle())
                .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
            }
            .buttonStyle(.plain)
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkOnDark.opacity(0.88))
        }
    }

    // MARK: - Result Overlay (Floating Inline Bilingual Bubble + Compact Vocab Found Card)

    @ViewBuilder
    private func resultOverlayLayer() -> some View {
        let candidates = askState.candidates
        let safeIndex = candidates.isEmpty ? 0 : min(Int(askState.selectedCandidateIndex), candidates.count - 1)
        let activeCandidate = candidates.isEmpty ? nil : candidates[safeIndex]

        VStack(spacing: 12) {
            Spacer().frame(height: 68)

            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if let q = askState.askedQuestion, !q.isEmpty {
                        HStack {
                            Spacer()
                            Text(q)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkOnDark)
                                .padding(.horizontal, 14)
                                .padding(.vertical, 8)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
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

            // Follow-up bar pinned above bottom nav bar (hidden while Thinking stage is active)
            if !askState.isThinkingBeforeCard {
                HStack(spacing: 10) {
                    Button { triggerTapToSpeak(isFollowUp: true) } label: {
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

                    Button { showKeyboardSheet = true } label: {
                        WordwayIcon(glyph: .keyboard, tint: WordwayColors.inkOnDark, size: 18)
                            .frame(width: 44, height: 44)
                            .background(WordwayColors.cameraGlass)
                            .clipShape(Circle())
                            .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
                    }
                    .buttonStyle(.plain)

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
                .padding(.bottom, 100)
            } else {
                Spacer().frame(height: 100)
            }
        }
    }

    @ViewBuilder
    private func inlineBilingualBubble(
        segments: [ResponseSegment],
        response: Response?,
        isStreaming: Bool = false
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            // Inline bilingual flowing text highlighting target language phrases, streamed real-time
            let baseText = segments.reduce(Text("")) { acc, seg in
                let isTarget = seg.lang != LanguageCode.vi
                let prefix = acc == Text("") ? Text("") : Text(" ")
                let styled = isTarget
                    ? Text(seg.text).font(WordwayFonts.titleMedium).foregroundColor(WordwayColors.brandTangerine)
                    : Text(seg.text).font(WordwayFonts.bodyLarge).foregroundColor(WordwayColors.inkOnDark)
                return acc + prefix + styled
            }
            let renderedText = isStreaming
                ? baseText + Text(" ▍").font(WordwayFonts.titleMedium).foregroundColor(WordwayColors.brandTangerine)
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
                        .padding(.horizontal, 11)
                        .padding(.vertical, 6)
                        .background(WordwayColors.brandTangerine)
                        .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)

                    Button { store.core.ask.replayResponse(slow: true) } label: {
                        Text("Nghe chậm")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkOnDark)
                            .padding(.horizontal, 11)
                            .padding(.vertical, 6)
                            .background(Color.white.opacity(0.14))
                            .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)

                    Spacer()

                    if let followUp = resp.followUpSuggestion, !followUp.isEmpty {
                        Button {
                            submitPointAndSpeakAsk(question: followUp, keepCurrentFrame: true)
                        } label: {
                            Text("Gợi ý hỏi tiếp →")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.brandTangerine)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
        .padding(16)
        .background(Color(hex: 0x1E1915).opacity(0.88))
        .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 22, style: .continuous)
                .stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5)
        )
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
                                WordwayColors.brandTangerine.opacity(0.36),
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

                #if canImport(UIKit)
                if let img = loadLocalImage(stickerUri) {
                    Image(uiImage: img)
                        .resizable()
                        .scaledToFit()
                        .frame(width: 64, height: 64)
                        .offset(y: thinkingPulse ? -4 : 4)
                } else {
                    WordwayMascotView(pose: .thinking, height: 58, animated: true, showShadow: false, showSparkles: true)
                }
                #else
                WordwayMascotView(pose: .thinking, height: 58, animated: true, showShadow: false, showSparkles: true)
                #endif
            }
            .frame(width: 72, height: 72)

            VStack(alignment: .leading, spacing: 5) {
                HStack(spacing: 6) {
                    Text(detected != nil ? "Đã nhận diện \(detected!.term)" : "Đang suy luận")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .lineLimit(1)
                    HStack(spacing: 4) {
                        ForEach(0..<3, id: \.self) { idx in
                            Circle()
                                .fill(WordwayColors.brandTangerine.opacity(thinkingPulse ? (idx == 1 ? 1.0 : 0.45) : (idx == 1 ? 0.45 : 1.0)))
                                .frame(width: 6, height: 6)
                                .offset(y: thinkingPulse ? (idx % 2 == 0 ? -2 : 2) : (idx % 2 == 0 ? 2 : -2))
                        }
                    }
                }
                Text(
                    detected != nil
                        ? "Đang tạo thẻ từ vựng cho “\(detected!.senseVi)”..."
                        : (stickerUri != nil ? "Đã tách sticker · Đang phân tích song ngữ..." : "Đang tách vật thể thành sticker và phân tích...")
                )
                .font(WordwayFonts.bodySmall)
                .foregroundColor(WordwayColors.inkOnDark.opacity(0.80))
                .lineLimit(2)
            }

            Spacer(minLength: 4)

            Button(action: resetToLiveCamera) {
                WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 15)
                    .frame(width: 38, height: 38)
                    .background(Color.white.opacity(0.14))
                    .clipShape(Circle())
                    .overlay(Circle().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1))
            }
            .buttonStyle(.plain)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .background(WordwayColors.cameraGlass)
        .clipShape(RoundedRectangle(cornerRadius: 26, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 26, style: .continuous)
                .stroke(WordwayColors.brandTangerine.opacity(0.55), lineWidth: 1.5)
        )
        .onAppear {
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
                // Circular cropped object photo + pencil edit button (44pt hit target)
                ZStack(alignment: .bottomTrailing) {
                    circularObjectThumbnail(photoUri: displayPhotoUri, label: candidate.term)

                    Button {
                        WordwayHaptics.selection()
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
                enabled: !isSaved,
                compact: true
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
        #if canImport(UIKit)
        if let img = loadLocalImage(photoUri) {
            if isSticker {
                ZStack {
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(WordwayColors.heroPeachBg)
                    Image(uiImage: img)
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
                Image(uiImage: img)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 74, height: 74)
                    .clipShape(Circle())
                    .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
            }
        } else {
            WordwayPhotoVisual(photoUri: photoUri, label: label, height: 74, cornerRadius: 37)
                .frame(width: 74, height: 74)
                .clipShape(Circle())
                .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
        }
        #else
        WordwayPhotoVisual(photoUri: photoUri, label: label, height: 74, cornerRadius: 37)
            .frame(width: 74, height: 74)
            .clipShape(Circle())
            .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 2.5))
        #endif
    }

    // MARK: - Auxiliary Sheets (Keyboard, Scenarios, Persona)

    @ViewBuilder
    private func keyboardAskSheet() -> some View {
        let langLower = targetLanguageName.lowercased()
        let suggestions = [
            "Vật trong ảnh này \(langLower) gọi là gì?",
            "Đặt 1 câu giao tiếp ngắn với vật này bằng \(langLower)",
            "Phân biệt các cách gọi tự nhiên của vật này",
        ]
        WordwayBottomSheetOverlay(
            title: "Nhập câu hỏi nhanh",
            subtitle: "Gõ câu hỏi tiếng Việt hoặc từ vựng gắn với khung hình hiện tại",
            badgePose: .book,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { showKeyboardSheet = false }
        ) {
            WordwayTextField(
                label: "Câu hỏi của bạn",
                placeholder: "Ví dụ: Vật này \(langLower) nói sao cho tự nhiên?",
                text: $keyboardDraft
            )
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 8) {
                    ForEach(suggestions, id: \.self) { prompt in
                        WordwayTonalChip(text: prompt, selected: false) {
                            keyboardDraft = prompt
                        }
                    }
                }
            }
            WordwayPrimaryButton(
                text: "Gửi câu hỏi",
                icon: .forward,
                tone: .burntOrange,
                enabled: !keyboardDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ) {
                let q = keyboardDraft
                keyboardDraft = ""
                showKeyboardSheet = false
                submitPointAndSpeakAsk(question: q, keepCurrentFrame: showResultOverlay)
            }
        } footerContent: {
            EmptyView()
        }
    }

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
                    WordwayHaptics.selection()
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

    private static func formatMb(_ bytes: Int64) -> String {
        String(format: "%.1f", Double(max(0, bytes)) / (1024.0 * 1024.0))
    }

    private static func formatSpeed(_ bytesPerSecond: Int64) -> String {
        if bytesPerSecond <= 0 {
            return "Đang kết nối..."
        }
        if bytesPerSecond >= 1024 * 1024 {
            return String(format: "%.1f MB/s", Double(bytesPerSecond) / (1024.0 * 1024.0))
        }
        return String(format: "%.0f KB/s", Double(bytesPerSecond) / 1024.0)
    }

    private static func formatEta(_ etaSeconds: KotlinLong?) -> String? {
        guard let secs = etaSeconds?.int64Value, secs > 0 else { return nil }
        if secs < 60 {
            return "còn \(secs) giây"
        }
        if secs < 3600 {
            let mins = secs / 60
            let rem = secs % 60
            return rem > 0 ? "còn \(mins) phút \(rem) giây" : "còn \(mins) phút"
        }
        let hrs = secs / 3600
        let mins = (secs % 3600) / 60
        return mins > 0 ? "còn \(hrs) giờ \(mins) phút" : "còn \(hrs) giờ"
    }

    private static func packPromptTitle(_ prompt: PackPrompt?) -> String {
        guard let prompt else { return "" }
        switch onEnum(of: prompt) {
        case .wifiRequired:
            return "Cần kết nối Wi-Fi"
        case .insufficientStorage:
            return "Không đủ bộ nhớ trống"
        }
    }

    private static func packPromptMessage(_ prompt: PackPrompt) -> String {
        switch onEnum(of: prompt) {
        case .wifiRequired(let wifi):
            return wifi.messageVi
        case .insufficientStorage(let storage):
            return storage.messageVi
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
                let sizeGb = Double(totalBytes) / (1024.0 * 1024.0 * 1024.0)
                let progress = min(1.0, max(0.0, Double(banner.downloadedBytes) / Double(totalBytes)))
                let percent = min(100, max(0, Int((progress * 100.0).rounded())))
                let ctaLabel: String = {
                    if banner.isResume { return "Tiếp tục tải gói AI" }
                    if banner.errorMessageVi != nil { return "Thử tải lại gói AI" }
                    return String(format: "Tải gói AI ngoại tuyến (~%.1f GB)", sizeGb)
                }()

                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: true, showShadow: false)
                    Text("Tải gói AI để học ngoại tuyến")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text(
                        String(
                            format: "Tải %@ (~%.1f GB qua Wi-Fi) một lần để chỉ camera hỏi từ mọi lúc không cần mạng.",
                            banner.displayName,
                            sizeGb
                        )
                    )
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)

                    if banner.downloadedBytes > 0 {
                        WordwayProgressBar(
                            progress: progress,
                            fillColor: WordwayColors.actionOrangePrimary
                        )
                        Text("\(Self.formatMb(banner.downloadedBytes)) / \(Self.formatMb(totalBytes)) MB (\(percent)%)")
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
                let etaSuffix = Self.formatEta(banner.etaSeconds).map { " · \($0)" } ?? ""

                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: true, showShadow: false)
                    Text("Đang tải gói AI ngoại tuyến")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text(banner.displayName)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(banner.progressFraction))),
                        fillColor: WordwayColors.actionOrangePrimary
                    )
                    Text(
                        "\(banner.percent)% · \(Self.formatMb(banner.downloadedBytes)) / \(Self.formatMb(banner.totalBytes)) MB · \(Self.formatSpeed(banner.speedBytesPerSec))\(etaSuffix)"
                    )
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
                onboardingCardContainer {
                    WordwayMascotView(pose: .camera, height: 78, animated: true, showShadow: false)
                    Text("Đang xác minh gói AI")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .multilineTextAlignment(.center)
                    Text(banner.displayName)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                        .multilineTextAlignment(.center)

                    WordwayProgressBar(
                        progress: 1.0,
                        fillColor: WordwayColors.actionGreenPrimary
                    )
                    Text("Đang kiểm tra toàn vẹn tệp tải về (\(Self.formatMb(banner.totalBytes)) MB)...")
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
        .alert(
            Self.packPromptTitle(store.modelPacksState.activePrompt),
            isPresented: Binding(
                get: { store.modelPacksState.activePrompt != nil },
                set: { presented in
                    if !presented && store.modelPacksState.activePrompt != nil {
                        _ = store.core.modelPacks.resolvePrompt(choice: PackPromptChoice.dismiss)
                    }
                }
            )
        ) {
            if let prompt = store.modelPacksState.activePrompt {
                switch onEnum(of: prompt) {
                case .wifiRequired:
                    Button("Tải bằng 4G/5G") {
                        _ = store.core.modelPacks.resolvePrompt(
                            choice: PackPromptChoice.allowCellularAndRetry
                        )
                    }
                    Button("Để sau", role: .cancel) {
                        _ = store.core.modelPacks.resolvePrompt(choice: PackPromptChoice.dismiss)
                    }
                case .insufficientStorage:
                    Button("Đã hiểu", role: .cancel) {
                        _ = store.core.modelPacks.resolvePrompt(choice: PackPromptChoice.dismiss)
                    }
                }
            }
        } message: {
            if let prompt = store.modelPacksState.activePrompt {
                Text(Self.packPromptMessage(prompt))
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
