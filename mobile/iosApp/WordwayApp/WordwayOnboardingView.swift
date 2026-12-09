import SwiftUI
import WordwayShared

extension IosOnboardingLanguage {
    var domainTargetLanguage: TargetLanguageCode {
        switch self {
        case .en: return .en
        case .ja: return .ja
        case .ko: return .ko
        case .zh: return .zh
        case .fr: return .fr
        }
    }
}

extension IosOnboardingLevel {
    var domainLevel: Level {
        switch self {
        case .a1: return .a1
        case .a2: return .a2
        case .b1: return .b1
        case .b2: return .b2
        case .c1: return .c1
        }
    }
}

extension IosOnboardingPersona {
    var domainPersona: Persona {
        switch self {
        case .buddy: return .buddy
        case .coach: return .coach
        case .traveler: return .traveler
        }
    }
}

extension IosOnboardingDraft {
    var domainTargetLanguage: TargetLanguageCode { targetLanguage.domainTargetLanguage }
    var domainLevel: Level { level.domainLevel }
    var domainPersona: Persona { persona.domainPersona }
}

/// Duolingo-inspired single-decision first-run onboarding wizard (CanvasCream, glossy 3D progress bar,
/// Bé Cam poses + speech bubbles, split Level/Persona steps, Camera/Mic permission pre-primers,
/// non-blocking AI setup, and optional Moments vs. Offline choice gated by `enableMoments`).
struct WordwayOnboardingView: View {
    var store: WordwayStore
    @Binding var draft: IosOnboardingDraft
    var enableMoments: Bool
    var isAuthOverlayPresented: Bool = false
    var onFinished: () -> Void
    var onOpenPreOnboardingAuth: () -> Void

    @State private var didPlayWelcomeAudio: Bool = false
    @State private var showCloudConsentDialog: Bool = false

    init(
        store: WordwayStore,
        draft: Binding<IosOnboardingDraft>,
        enableMoments: Bool = false,
        isAuthOverlayPresented: Bool = false,
        onFinished: @escaping () -> Void,
        onOpenPreOnboardingAuth: @escaping () -> Void = {}
    ) {
        self.store = store
        self._draft = draft
        self.enableMoments = enableMoments
        self.isAuthOverlayPresented = isAuthOverlayPresented
        self.onFinished = onFinished
        self.onOpenPreOnboardingAuth = onOpenPreOnboardingAuth
    }

    private var hapticsEnabled: Bool {
        store.learnerState.learner.hapticsEnabled
    }

    private var isCameraGranted: Bool {
        store.cameraController.availability == .liveReady
    }

    private var isMicAndSpeechGranted: Bool {
        store.audioRecorder.availability == .ready
            && (store.speechRecognizer.authorizationState == .authorized
                || store.speechRecognizer.authorizationState == .unavailable)
    }

    private func goNext() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        withAnimation(.easeInOut(duration: 0.22)) {
            draft = draft.advance()
        }
    }

    private func goBack() {
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        withAnimation(.easeInOut(duration: 0.22)) {
            draft = draft.back()
        }
    }

    private func finishOnboarding() {
        store.setBackgroundMusicActive(false)
        let ok = store.completeOnboarding(
            targetLanguage: draft.domainTargetLanguage,
            level: draft.domainLevel,
            persona: draft.domainPersona,
            dailyGoalMinutes: draft.dailyGoalMinutes
        )
        guard ok else { return }
        store.playSoundEffect(.lessonFanfare)
        WordwayHaptics.success(enabled: hapticsEnabled)
        onFinished()
    }

    private func openPreOnboardingAuth() {
        store.setBackgroundMusicActive(false)
        store.playSoundEffect(.tap)
        WordwayHaptics.selection(enabled: hapticsEnabled)
        onOpenPreOnboardingAuth()
    }

    var body: some View {
        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()
            if draft.step == .welcome {
                WordwaySceneryBackdrop(showMeadowHills: true, showCornerBlobs: true, showSparkles: true)
            } else {
                WordwaySceneryBackdrop(showMeadowHills: false, showCornerBlobs: true, showSparkles: false)
            }

            VStack(spacing: 0) {
                // Top progress bar header
                HStack(spacing: 12) {
                    if draft.canGoBack {
                        WordwayIconButton(
                            glyph: .back,
                            size: 44,
                            cornerRadius: 14,
                            accessibilityLabelText: "Quay lại",
                            action: goBack
                        )
                    } else {
                        Spacer().frame(width: 44, height: 44)
                    }

                    WordwayProgressBar(
                        progress: draft.progressFraction,
                        fillColor: WordwayColors.actionGreenPrimary,
                        height: 14
                    )

                    Text("\(draft.step.stepNumber)/\(draft.totalSteps)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                        .frame(minWidth: 34, alignment: .trailing)
                }
                .padding(.horizontal, 16)
                .padding(.top, 12)
                .padding(.bottom, 10)

                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        switch draft.step {
                        case .welcome:
                            welcomeStepContent()
                        case .language:
                            languageStepContent()
                        case .level:
                            levelStepContent()
                        case .persona:
                            personaStepContent()
                        case .dailyGoal:
                            dailyGoalStepContent()
                        case .permissions:
                            permissionsStepContent()
                        case .aiSetup:
                            aiSetupStepContent()
                        case .accountChoice:
                            accountChoiceStepContent()
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 8)
                    .padding(.bottom, 24)
                }

                bottomActionFooter()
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
        .onAppear {
            store.cameraController.refreshAvailability()
            store.audioRecorder.refreshAvailability()
            store.speechRecognizer.refreshAvailability()
            if !didPlayWelcomeAudio {
                didPlayWelcomeAudio = true
                store.playSoundEffect(.onboardingWelcome)
            }
            if !isAuthOverlayPresented {
                store.setBackgroundMusicActive(true)
            }
        }
        .onChange(of: isAuthOverlayPresented) { _, presented in
            store.setBackgroundMusicActive(!presented)
        }
        .onDisappear {
            store.setBackgroundMusicActive(false)
        }
    }

    // MARK: - Step 1: Welcome

    @ViewBuilder
    private func welcomeStepContent() -> some View {
        VStack(spacing: 16) {
            Spacer().frame(height: 8)
            WordwayWordmark(fontSize: 30, showRays: true, showOrangeEmblem: true)
            WordwayMascotView(pose: .celebrate, height: 164, animated: true, showShadow: true, showSparkles: true)

            OnboardingSpeechBubble(
                text: "Chào bạn! Mình là Bé Cam. Hãy cùng thiết lập lộ trình học ngoại ngữ quanh bạn chỉ trong vài chạm nhé!"
            )

            VStack(spacing: 10) {
                welcomeHighlightRow(
                    icon: .camera,
                    title: "Chụp đồ vật thật quanh bạn",
                    subtitle: "Hướng camera vào đồ vật hoặc chữ viết để hiểu nghĩa và cách dùng tự nhiên."
                )
                welcomeHighlightRow(
                    icon: .mic,
                    title: "Hỏi bằng tiếng Việt, nghe phát âm chuẩn",
                    subtitle: "Tự do chụp, nói hoặc nhập câu hỏi mà vẫn giữ trọn quyền riêng tư trên máy."
                )
                welcomeHighlightRow(
                    icon: .gamepad,
                    title: "Lưu thẻ và ôn qua trò chơi ngắn",
                    subtitle: "Nhớ từ lâu hơn nhờ lịch ôn tập giãn cách và minigame phản xạ mỗi ngày."
                )
            }
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder
    private func welcomeHighlightRow(icon: WordwayIconGlyph, title: String, subtitle: String) -> some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(WordwayColors.heroPeachBg)
                    .frame(width: 42, height: 42)
                    .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1.5))
                WordwayIcon(glyph: icon, tint: WordwayColors.actionOrangePrimary, size: 20)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(WordwayFonts.titleSmall)
                    .foregroundColor(WordwayColors.inkPrimary)
                Text(subtitle)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(14)
        .background(WordwayColors.surfaceElevated)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }

    // MARK: - Step 2: Target Language

    @ViewBuilder
    private func languageStepContent() -> some View {
        mascotSpeechHeader(
            pose: .explore,
            message: "Bạn muốn học ngôn ngữ nào trước? Bạn có thể thêm ngôn ngữ khác bất cứ lúc nào."
        )

        WordwayPillTag(
            text: "Ngôn ngữ gốc: Tiếng Việt",
            icon: .check,
            background: WordwayColors.actionGreenSoft,
            foreground: WordwayColors.pamGoodInk,
            borderColor: nil
        )

        VStack(spacing: 10) {
            ForEach(IosOnboardingLanguage.supportedV1Languages) { item in
                let selected = draft.targetLanguage == item
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingLanguage(item)
                } content: {
                    HStack(spacing: 12) {
                        Text(item.badgeText)
                            .font(WordwayFonts.labelButton)
                            .foregroundColor(selected ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                            .frame(width: 44, height: 44)
                            .background(selected ? WordwayColors.surfaceWarmActive : WordwayColors.surfaceTonal)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.titleVi)
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(item.subtitleVi)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }

    // MARK: - Step 3: Level

    @ViewBuilder
    private func levelStepContent() -> some View {
        let scaleName = IosProficiencyScale.levelScaleName(for: draft.targetLanguage)
        mascotSpeechHeader(
            pose: .book,
            message: "Trình độ \(draft.targetLanguage.titleVi) hiện tại của bạn đang ở mức nào? Bé Cam sẽ điều chỉnh độ khó lời giải thích vừa vặn nhất."
        )

        WordwayPillTag(
            text: "Thang \(scaleName) · \(draft.targetLanguage.titleVi)",
            icon: .star,
            background: WordwayColors.surfaceTonal,
            foreground: WordwayColors.actionOrangeInk,
            borderColor: WordwayColors.borderTonal
        )

        VStack(spacing: 10) {
            ForEach(IosOnboardingLevel.allCases) { item in
                let selected = draft.level == item
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingLevel(item)
                } content: {
                    HStack(spacing: 12) {
                        OnboardingSignalBars(filledBars: item.signalBars, active: selected)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.titleVi(for: draft.targetLanguage))
                                .font(WordwayFonts.titleSmall)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(item.subtitleVi)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }

    // MARK: - Step 4: Tutor Persona

    @ViewBuilder
    private func personaStepContent() -> some View {
        mascotSpeechHeader(
            pose: .thinking,
            message: "Bạn thích phong cách gia sư nào đồng hành cùng mình? Bạn luôn có thể đổi lại sau."
        )

        VStack(spacing: 10) {
            ForEach(IosOnboardingPersona.allCases) { item in
                let persona = item.domainPersona
                let selected = draft.persona == item
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingPersona(item)
                } content: {
                    VStack(alignment: .leading, spacing: 3) {
                        Text(persona.displayNameVi)
                            .font(WordwayFonts.titleMedium)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Text(persona.descriptionVi)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    // MARK: - Step 4: Daily Goal

    @ViewBuilder
    private func dailyGoalStepContent() -> some View {
        let goals: [(minutes: Int, title: String, subtitle: String, recommended: Bool)] = [
            (5, "5 phút / ngày", "Nhẹ nhàng — duy trì thói quen mỗi ngày", false),
            (10, "10 phút / ngày", "Đều đặn — vừa đủ để nhớ từ bền vững", true),
            (15, "15 phút / ngày", "Nghiêm túc — mở rộng vốn từ rõ rệt mỗi tuần", false),
            (20, "20 phút / ngày", "Tăng tốc — luyện tập sâu cùng minigame", false),
        ]

        mascotSpeechHeader(
            pose: .arcade,
            message: "Đặt mục tiêu ngắn mỗi ngày giúp bạn giữ chuỗi học tập thật dễ dàng!"
        )

        VStack(spacing: 10) {
            ForEach(goals, id: \.minutes) { goal in
                let selected = draft.dailyGoalMinutes == goal.minutes
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingDailyGoal(goal.minutes)
                } content: {
                    HStack(spacing: 12) {
                        VStack(alignment: .leading, spacing: 3) {
                            HStack(spacing: 8) {
                                Text(goal.title)
                                    .font(WordwayFonts.titleMedium)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkPrimary)
                                if goal.recommended {
                                    WordwayPillTag(
                                        text: "Khuyên dùng",
                                        background: WordwayColors.actionGreenSoft,
                                        foreground: WordwayColors.pamGoodInk,
                                        borderColor: nil
                                    )
                                }
                            }
                            Text(goal.subtitle)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }

    // MARK: - Step 5: Camera & Mic Permission Pre-Primers

    @ViewBuilder
    private func permissionsStepContent() -> some View {
        mascotSpeechHeader(
            pose: .mic,
            message: "Cho phép Camera và Micro để Bé Cam giúp bạn chụp đồ vật và hỏi bài bằng giọng nói nhé."
        )

        WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(isCameraGranted ? WordwayColors.actionGreenSoft : WordwayColors.heroPeachBg)
                        .frame(width: 46, height: 46)
                    WordwayIcon(
                        glyph: isCameraGranted ? .check : .camera,
                        tint: isCameraGranted ? WordwayColors.pamGoodInk : WordwayColors.actionOrangePrimary,
                        size: 22
                    )
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Quyền Camera")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Dùng để chụp đồ vật và bảng hiệu quanh bạn. Ảnh được xử lý ưu tiên ngay trên máy.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            if isCameraGranted {
                WordwayPillTag(
                    text: "Đã cấp quyền Camera",
                    icon: .check,
                    background: WordwayColors.actionGreenSoft,
                    foreground: WordwayColors.pamGoodInk,
                    borderColor: nil
                )
            } else {
                WordwaySecondaryButton(
                    text: store.cameraController.availability == .permissionDenied
                        ? "Đã từ chối — mở Cài đặt sau"
                        : "Cấp quyền Camera",
                    icon: .camera,
                    compact: true
                ) {
                    store.playSoundEffect(.tap)
                    store.cameraController.requestPermission()
                }
            }
        }

        WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
            HStack(spacing: 12) {
                ZStack {
                    Circle()
                        .fill(isMicAndSpeechGranted ? WordwayColors.actionGreenSoft : WordwayColors.heroPeachBg)
                        .frame(width: 46, height: 46)
                    WordwayIcon(
                        glyph: isMicAndSpeechGranted ? .check : .mic,
                        tint: isMicAndSpeechGranted ? WordwayColors.pamGoodInk : WordwayColors.actionOrangePrimary,
                        size: 22
                    )
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text("Quyền Micro & Nhận dạng giọng nói")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Dùng khi bạn chạm Nói để đặt câu hỏi tiếng Việt hoặc luyện phát âm từ vựng.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            if isMicAndSpeechGranted {
                WordwayPillTag(
                    text: "Đã cấp quyền Micro",
                    icon: .check,
                    background: WordwayColors.actionGreenSoft,
                    foreground: WordwayColors.pamGoodInk,
                    borderColor: nil
                )
            } else {
                WordwaySecondaryButton(text: "Cấp quyền Micro & Giọng nói", icon: .mic, compact: true) {
                    store.playSoundEffect(.tap)
                    store.audioRecorder.requestPermission { _ in
                        store.speechRecognizer.requestAuthorization()
                    }
                }
            }
        }
    }

    // MARK: - Step 6: Non-Blocking AI Setup

    @ViewBuilder
    private func aiSetupStepContent() -> some View {
        let recommendedId = store.learnerState.recommendedOfflinePackId
        let matchedPack = store.modelPacksState.visibleV1Items.first { $0.descriptor.id == recommendedId }
            ?? store.modelPacksState.visibleV1Items.first
        let packId = matchedPack?.descriptor.id ?? recommendedId
        let packTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: packId)
        let packSubtitle = WordwayDisplayLabels.shared.offlinePackFriendlySubtitleVi(packId: packId)
        let packSize = matchedPack.map {
            WordwayDisplayLabels.shared.formatBytesVi(bytes: $0.descriptor.sizeBytes)
        } ?? "2.4 GB"

        mascotSpeechHeader(
            pose: .thinking,
            message: "Sẵn sàng rồi! Bạn có thể tải ngầm gói AI ngoại tuyến qua Wi-Fi hoặc vào học ngay với bộ thẻ mẫu."
        )

        WordwayCard(
            cornerRadius: 24,
            padding: 18,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.borderTonal,
            showBottomLip: true,
            lipColor: WordwayColors.blobPeach
        ) {
            HStack(alignment: .top, spacing: 8) {
                VStack(alignment: .leading, spacing: 4) {
                    WordwayPillTag(
                        text: "Khuyên dùng cho máy này",
                        icon: .star,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: WordwayColors.actionGreenPrimary.opacity(0.35)
                    )
                    Text(packTitle)
                        .font(WordwayFonts.titleLarge)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("~\(packSize) · \(packSubtitle)")
                        .font(WordwayFonts.bodySmall)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                Spacer()
            }

            if let item = matchedPack {
                switch onEnum(of: item.stage) {
                case .installed:
                    WordwayPillTag(
                        text: "Đã cài sẵn trên máy",
                        icon: .check,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                case .downloading(let dl):
                    let downloaded = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.downloadedBytes)
                    let total = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.totalBytes)
                    let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                        statusDetailVi: dl.statusDetailVi ?? item.statusDetailVi,
                        speedBytesPerSec: dl.speedBytesPerSec,
                        etaSeconds: dl.etaSeconds
                    )
                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(item.progressFraction))),
                        fillColor: WordwayColors.actionOrangePrimary
                    )
                    Text("\(item.percent)% · \(downloaded) / \(total) · \(statusTail)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                case .verifying(let verifying):
                    let verifyLine = WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(
                        statusDetailVi: verifying.statusDetailVi ?? item.statusDetailVi
                    )
                    WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary)
                    Text(verifyLine)
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.pamGoodInk)
                case .paused(let paused):
                    let downloaded = WordwayDisplayLabels.shared.formatBytesVi(bytes: paused.downloadedBytes)
                    WordwaySecondaryButton(text: "Tiếp tục tải (\(downloaded))", compact: true) {
                        _ = store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)
                    }
                case .failed(let failed):
                    Text(failed.messageVi)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.dangerInk)
                    WordwaySecondaryButton(text: "Thử tải ngầm qua Wi-Fi", compact: true) {
                        _ = store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)
                    }
                case .notDownloaded, .mirrorUnavailable:
                    WordwaySecondaryButton(text: "Tải ngầm qua Wi-Fi (~\(packSize))", compact: true) {
                        store.playSoundEffect(.tap)
                        _ = store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)
                    }
                }
            }

            Text("Bạn không cần chờ tải xong — quá trình tải chạy nền và bạn có thể đổi lựa chọn trong Cài đặt.")
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkTertiary)
        }

        let onboardingSpeechIds = store.core.modelPacks.onboardingSpeechPackIds(
            targetLanguage: draft.domainTargetLanguage
        )
        let optionalAsrPackId = ModelPackCatalog.shared.optionalOnboardingAsrPackId(
            targetLanguage: draft.domainTargetLanguage
        )
        let speechById = Dictionary(
            uniqueKeysWithValues: store.modelPacksState.speechPackItems.map { ($0.descriptor.id, $0) }
        )
        let displaySpeechItems = onboardingSpeechIds.compactMap { speechById[$0] }
        let optionalAsrItem: ModelPackItemUi? = optionalAsrPackId.flatMap { optId in
            onboardingSpeechIds.contains(optId) ? nil : speechById[optId]
        }

        if !displaySpeechItems.isEmpty || optionalAsrItem != nil {
            WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                VStack(alignment: .leading, spacing: 4) {
                    Text("Giọng nói ngoại tuyến (TTS & ASR)")
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text("Tùy chọn tải giọng đọc đa ngôn ngữ (Supertonic 3) và nhận dạng giọng nói (Zipformer / Whisper) để học không cần mạng.")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                }

                VStack(spacing: 10) {
                    ForEach(displaySpeechItems, id: \.descriptor.id) { speechItem in
                        onboardingSpeechPackRow(item: speechItem, isOptionalExtra: false)
                    }
                    if let optionalAsrItem {
                        onboardingSpeechPackRow(item: optionalAsrItem, isOptionalExtra: true)
                    }
                }
            }
        }

        if store.endpointConfig.isCloudEnabled {
            let isCloudSelected = store.learnerState.processingMode == ProcessingMode.cloud
            WordwayCard(cornerRadius: 20, padding: 14) {
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 3) {
                        Text("Muốn dùng ngay không cần tải gói nặng?")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Text("Bạn có thể bật AI đám mây (không lưu ảnh) rồi tải gói ngoại tuyến sau.")
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    Spacer()
                }
                if isCloudSelected {
                    WordwayPillTag(
                        text: "Đang bật AI đám mây",
                        icon: .check,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                } else {
                    WordwaySecondaryButton(text: "Dùng ngay bằng AI đám mây", compact: true) {
                        store.playSoundEffect(.tap)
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
        }
    }

    @ViewBuilder
    private func onboardingSpeechPackRow(
        item: ModelPackItemUi,
        isOptionalExtra: Bool = false
    ) -> some View {
        let desc = item.descriptor
        let isAsr = desc.packRole == ModelPackRole.speechAsr
        let title = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: desc.id)
        let sizeText = WordwayDisplayLabels.shared.formatBytesVi(bytes: desc.sizeBytes)

        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .top, spacing: 10) {
                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 6) {
                        WordwayPillTag(
                            text: isAsr ? "Nhận dạng ASR" : "Giọng đọc TTS",
                            icon: isAsr ? .mic : .speaker,
                            background: WordwayColors.heroMintBg,
                            foreground: WordwayColors.pamGoodInk,
                            borderColor: nil
                        )
                        if isOptionalExtra {
                            WordwayPillTag(
                                text: "Tùy chọn · Luyện nói",
                                background: WordwayColors.surfaceTonal,
                                foreground: WordwayColors.actionOrangeInk,
                                borderColor: WordwayColors.borderTonal
                            )
                        }
                    }
                    Text(title)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(sizeText)
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                switch onEnum(of: item.stage) {
                case .installed:
                    WordwayPillTag(
                        text: "Đã cài",
                        icon: .check,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                case .downloading:
                    WordwayPillTag(
                        text: "\(item.percent)%",
                        background: WordwayColors.surfaceTonal,
                        foreground: WordwayColors.actionOrangeInk,
                        borderColor: WordwayColors.borderTonal
                    )
                case .verifying:
                    WordwayPillTag(
                        text: "Xác minh",
                        background: WordwayColors.surfaceTonal,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                case .paused:
                    WordwayPillTag(
                        text: "Tạm dừng",
                        background: WordwayColors.surfaceTonal,
                        foreground: WordwayColors.actionOrangeInk,
                        borderColor: nil
                    )
                case .failed:
                    WordwayPillTag(
                        text: "Lỗi tải",
                        background: WordwayColors.dangerSoft,
                        foreground: WordwayColors.dangerInk,
                        borderColor: nil
                    )
                case .notDownloaded, .mirrorUnavailable:
                    EmptyView()
                }
            }

            switch onEnum(of: item.stage) {
            case .installed:
                EmptyView()
            case .downloading(let dl):
                let downloaded = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.downloadedBytes)
                let total = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.totalBytes)
                let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                    statusDetailVi: dl.statusDetailVi ?? item.statusDetailVi,
                    speedBytesPerSec: dl.speedBytesPerSec,
                    etaSeconds: dl.etaSeconds
                )
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                HStack(alignment: .center, spacing: 8) {
                    Text("\(item.percent)% · \(downloaded) / \(total) · \(statusTail)")
                        .font(WordwayFonts.labelNav)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    WordwayGhostButton(text: "Tạm dừng") {
                        _ = store.core.modelPacks.pauseDownload(packId: desc.id)
                    }
                }
            case .verifying(let verifying):
                let verifyLine = WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(
                    statusDetailVi: verifying.statusDetailVi ?? item.statusDetailVi
                )
                WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary)
                Text(verifyLine)
                    .font(WordwayFonts.labelNav)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.pamGoodInk)
            case .paused(let paused):
                let downloaded = WordwayDisplayLabels.shared.formatBytesVi(bytes: paused.downloadedBytes)
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                WordwaySecondaryButton(text: "Tiếp tục tải (\(downloaded))", compact: true) {
                    store.playSoundEffect(.tap)
                    _ = store.core.modelPacks.downloadPack(packId: desc.id, allowCellularOverride: nil)
                }
            case .failed(let failed):
                Text(failed.messageVi)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.dangerInk)
                WordwaySecondaryButton(text: "Thử tải lại", compact: true) {
                    store.playSoundEffect(.tap)
                    _ = store.core.modelPacks.downloadPack(packId: desc.id, allowCellularOverride: nil)
                }
            case .notDownloaded:
                WordwayPrimaryButton(text: "Tải về", tone: .tangerine, compact: true) {
                    store.playSoundEffect(.tap)
                    _ = store.core.modelPacks.downloadPack(packId: desc.id, allowCellularOverride: nil)
                }
            case .mirrorUnavailable(let unavailable):
                Text(unavailable.noticeVi)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkTertiary)
            }
        }
        .padding(12)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.2)
        )
    }

    // MARK: - Step 8: Offline vs. Moments Account Choice (only when enableMoments == true)

    @ViewBuilder
    private func accountChoiceStepContent() -> some View {
        mascotSpeechHeader(
            pose: .friends,
            message: "Gần xong rồi! Bạn muốn học ngoại tuyến ngay hay kết nối tài khoản Moments để chia sẻ thẻ với bạn thân?"
        )

        VStack(spacing: 12) {
            OnboardingChoiceActionCard(
                badgeText: "Khuyên dùng · Riêng tư",
                title: "Chạy ngoại tuyến ngay",
                subtitle: "Không cần tài khoản. Toàn bộ Camera hỏi đáp, Bộ sưu tập, Ôn tập và Trò chơi hoạt động riêng tư ngay trên máy.",
                icon: .camera,
                palette: OnboardingChoicePalette(
                    badgeBg: WordwayColors.actionGreenSoft,
                    badgeInk: WordwayColors.pamGoodInk,
                    accentBg: WordwayColors.heroMintBg,
                    accentBorder: WordwayColors.actionGreenPrimary,
                    accentLip: WordwayColors.actionGreenLip,
                    iconTint: WordwayColors.actionGreenPrimary
                )
            ) {
                finishOnboarding()
            }

            OnboardingChoiceActionCard(
                badgeText: "Tùy chọn · Vòng bạn bè",
                title: "Đăng nhập hoặc tạo Moments",
                subtitle: "Chia sẻ ảnh từ vựng lên widget của nhóm bạn thân (tối đa 20 bạn). Hoàn toàn tách biệt với bộ thẻ ngoại tuyến.",
                icon: .heart,
                palette: OnboardingChoicePalette(
                    badgeBg: WordwayColors.surfaceWarmActive,
                    badgeInk: WordwayColors.actionOrangeInk,
                    accentBg: WordwayColors.heroPeachBg,
                    accentBorder: WordwayColors.actionOrangePrimary,
                    accentLip: WordwayColors.brandTangerineLip,
                    iconTint: WordwayColors.actionOrangePrimary
                )
            ) {
                openPreOnboardingAuth()
            }
        }
    }

    // MARK: - Shared Onboarding Building Blocks

    @ViewBuilder
    private func mascotSpeechHeader(pose: WordwayMascotPose, message: String) -> some View {
        HStack(alignment: .center, spacing: 12) {
            WordwayMascotView(pose: pose, height: 84, animated: false, showShadow: false)
            OnboardingSpeechBubble(text: message)
        }
    }

    @ViewBuilder
    private func bottomActionFooter() -> some View {
        VStack(spacing: 8) {
            WordwayDivider()
            VStack(spacing: 8) {
                switch draft.step {
                case .welcome:
                    WordwayPrimaryButton(text: "Bắt đầu", icon: .forward, tone: .tangerine, action: goNext)
                    if enableMoments {
                        WordwayGhostButton(text: "Đã có tài khoản? Đăng nhập") {
                            openPreOnboardingAuth()
                        }
                    }
                case .dailyGoal:
                    WordwayPrimaryButton(
                        text: "Mình cam kết!",
                        icon: .check,
                        tone: .tangerine,
                        enabled: draft.canAdvance,
                        action: goNext
                    )
                case .permissions:
                    WordwayPrimaryButton(text: "Tiếp tục", icon: .forward, tone: .tangerine, action: goNext)
                    WordwayGhostButton(text: "Để sau", action: goNext)
                case .aiSetup:
                    if enableMoments {
                        WordwayPrimaryButton(
                            text: "Tiếp tục",
                            icon: .forward,
                            tone: .tangerine,
                            enabled: draft.canAdvance,
                            action: goNext
                        )
                    } else {
                        WordwayPrimaryButton(
                            text: "Bắt đầu học ngay",
                            icon: .check,
                            tone: .success,
                            enabled: draft.canAdvance,
                            action: finishOnboarding
                        )
                    }
                case .accountChoice:
                    WordwayGhostButton(text: "Đã có tài khoản? Đăng nhập") {
                        openPreOnboardingAuth()
                    }
                default:
                    WordwayPrimaryButton(
                        text: "Tiếp tục",
                        icon: .forward,
                        tone: .tangerine,
                        enabled: draft.canAdvance,
                        action: goNext
                    )
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 12)
            .padding(.bottom, 16)
        }
        .background(WordwayColors.canvasCream)
    }
}

private struct OnboardingChoicePalette {
    let badgeBg: Color
    let badgeInk: Color
    let accentBg: Color
    let accentBorder: Color
    let accentLip: Color
    let iconTint: Color
}

private struct OnboardingChoiceActionCard: View {
    let badgeText: String
    let title: String
    let subtitle: String
    let icon: WordwayIconGlyph
    let palette: OnboardingChoicePalette
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 10) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .fill(WordwayColors.surfaceElevated)
                            .frame(width: 44, height: 44)
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(palette.accentBorder.opacity(0.35), lineWidth: 1.5)
                            )
                        WordwayIcon(glyph: icon, tint: palette.iconTint, size: 22, filled: true)
                    }
                    VStack(alignment: .leading, spacing: 4) {
                        WordwayPillTag(
                            text: badgeText,
                            background: palette.badgeBg,
                            foreground: palette.badgeInk,
                            borderColor: nil
                        )
                        Text(title)
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)
                    }
                    Spacer()
                    WordwayIcon(glyph: .forward, tint: palette.iconTint, size: 18)
                }
                Text(subtitle)
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.leading)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(16)
            .background(palette.accentBg)
            .clipShape(RoundedRectangle(cornerRadius: 22, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .stroke(palette.accentBorder, lineWidth: 2)
            )
            .background(
                RoundedRectangle(cornerRadius: 22, style: .continuous)
                    .fill(palette.accentLip)
                    .offset(y: 4)
            )
            .padding(.bottom, 4)
        }
        .buttonStyle(.plain)
    }
}

private struct OnboardingSpeechBubble: View {
    let text: String

    var body: some View {
        Text(text)
            .font(WordwayFonts.bodyMedium)
            .foregroundColor(WordwayColors.inkPrimary)
            .lineSpacing(3)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 12)
            .background(WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
            )
    }
}

private struct OnboardingSelectionCard<Content: View>: View {
    let selected: Bool
    let action: () -> Void
    @ViewBuilder let content: () -> Content

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                content()
                ZStack {
                    Circle()
                        .fill(selected ? WordwayColors.actionGreenPrimary : WordwayColors.surfaceMuted)
                        .frame(width: 26, height: 26)
                        .overlay(
                            Circle().stroke(
                                selected ? WordwayColors.actionGreenPrimary : WordwayColors.borderInputRest,
                                lineWidth: 1.5
                            )
                        )
                    if selected {
                        WordwayIcon(glyph: .check, tint: WordwayColors.inkOnDark, size: 14, strokeWidth: 2.6)
                    }
                }
            }
            .padding(14)
            .background(selected ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .stroke(
                        selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                        lineWidth: selected ? 2 : 1.5
                    )
            )
            .background(
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(selected ? WordwayColors.brandTangerineLip : WordwayColors.lipNeutral)
                    .offset(y: 3)
            )
            .padding(.bottom, 3)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

private struct OnboardingSignalBars: View {
    let filledBars: Int
    let active: Bool

    var body: some View {
        HStack(alignment: .bottom, spacing: 3) {
            ForEach(1...5, id: \.self) { idx in
                let barHeight = CGFloat(6 + idx * 4)
                let filled = idx <= filledBars
                RoundedRectangle(cornerRadius: 2, style: .continuous)
                    .fill(
                        filled
                            ? (active ? WordwayColors.actionOrangePrimary : WordwayColors.actionGreenPrimary)
                            : WordwayColors.borderCrisp
                    )
                    .frame(width: 5, height: barHeight)
            }
        }
        .frame(width: 40, height: 28, alignment: .bottom)
    }
}
