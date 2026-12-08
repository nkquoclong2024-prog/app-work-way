import SwiftUI
import WordwayShared

/// 6-step Duolingo-inspired first-run onboarding wizard (CanvasCream, glossy 3D progress bar,
/// Bé Cam poses + pointed speech bubbles, Camera/Mic permission pre-primers, non-blocking AI setup).
struct WordwayOnboardingView: View {
    var store: WordwayStore
    var onFinished: () -> Void

    @State private var draft = IosOnboardingDraft()
    @State private var didPlayWelcomeAudio: Bool = false

    private var hapticsEnabled: Bool {
        store.learnerState.learner.hapticsEnabled
    }

    private var selectedTargetLanguage: TargetLanguageCode {
        switch draft.targetLanguageCode {
        case "ja": return .ja
        case "ko": return .ko
        case "zh": return .zh
        case "fr": return .fr
        default: return .en
        }
    }

    private var selectedLevel: Level {
        switch draft.levelCode {
        case "A2": return .a2
        case "B1": return .b1
        case "B2": return .b2
        case "C1": return .c1
        default: return .a1
        }
    }

    private var selectedPersona: Persona {
        switch draft.personaCode {
        case "COACH": return .coach
        case "TRAVELER": return .traveler
        default: return .buddy
        }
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
            targetLanguage: selectedTargetLanguage,
            level: selectedLevel,
            persona: selectedPersona,
            dailyGoalMinutes: draft.dailyGoalMinutes
        )
        guard ok else { return }
        store.playSoundEffect(.lessonFanfare)
        WordwayHaptics.success(enabled: hapticsEnabled)
        onFinished()
    }

    private func friendlyPackTitle(packId: String, fallback: String) -> String {
        if packId == ModelPackCatalog.shared.CORE_OFFLINE_E4B_PACK_ID {
            return "Gói AI Cao cấp"
        }
        if packId == ModelPackCatalog.shared.CORE_OFFLINE_PACK_ID {
            return "Gói AI Tiêu chuẩn"
        }
        return fallback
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

                    Text("\(draft.step.stepNumber)/\(IosOnboardingStep.totalSteps)")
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
                        case .levelAndPersona:
                            levelAndPersonaStepContent()
                        case .dailyGoal:
                            dailyGoalStepContent()
                        case .permissions:
                            permissionsStepContent()
                        case .aiSetup:
                            aiSetupStepContent()
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 8)
                    .padding(.bottom, 24)
                }

                bottomActionFooter()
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
            store.setBackgroundMusicActive(true)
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
        let items: [(code: String, badge: String, title: String, subtitle: String)] = [
            ("en", "EN", "Tiếng Anh", "Giao tiếp hằng ngày, công việc và du lịch"),
            ("ja", "JA", "Tiếng Nhật", "Từ vựng đời sống kèm phiên âm dễ đọc"),
            ("ko", "KO", "Tiếng Hàn", "Giao tiếp tự nhiên, ẩm thực và văn hóa"),
            ("zh", "ZH", "Tiếng Trung", "Học qua đồ vật thực tế kèm Pinyin"),
            ("fr", "FR", "Tiếng Pháp", "Giao tiếp thanh lịch và du lịch"),
        ]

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
            ForEach(items, id: \.code) { item in
                let selected = draft.targetLanguageCode == item.code
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingLanguage(item.code)
                } content: {
                    HStack(spacing: 12) {
                        Text(item.badge)
                            .font(WordwayFonts.labelButton)
                            .foregroundColor(selected ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                            .frame(width: 44, height: 44)
                            .background(selected ? WordwayColors.surfaceWarmActive : WordwayColors.surfaceTonal)
                            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.title)
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(item.subtitle)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }
    }

    // MARK: - Step 3: Level & Tutor Persona

    @ViewBuilder
    private func levelAndPersonaStepContent() -> some View {
        let levels: [(code: String, bars: Int, title: String, subtitle: String)] = [
            ("A1", 1, "A1 · Mới bắt đầu", "Từ vựng quen thuộc và câu ngắn dễ nhớ"),
            ("A2", 2, "A2 · Cơ bản", "Giao tiếp tình huống đời sống hằng ngày"),
            ("B1", 3, "B1 · Trung cấp", "Mở rộng diễn đạt tự nhiên và ví dụ thực tế"),
            ("B2", 4, "B2 · Khá vững", "Phân biệt sắc thái từ và cách nói bản xứ"),
            ("C1", 5, "C1 · Thành thạo", "Ngữ cảnh chuyên sâu và cụm từ tinh tế"),
        ]
        let personas: [(code: String, persona: Persona)] = [
            ("BUDDY", .buddy),
            ("COACH", .coach),
            ("TRAVELER", .traveler),
        ]

        mascotSpeechHeader(
            pose: .book,
            message: "Trình độ hiện tại của bạn đang ở mức nào và bạn thích phong cách gia sư ra sao?"
        )

        Text("Trình độ hiện tại")
            .font(WordwayFonts.titleMedium)
            .foregroundColor(WordwayColors.inkPrimary)

        VStack(spacing: 8) {
            ForEach(levels, id: \.code) { item in
                let selected = draft.levelCode == item.code
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingLevel(item.code)
                } content: {
                    HStack(spacing: 12) {
                        OnboardingSignalBars(filledBars: item.bars, active: selected)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(item.title)
                                .font(WordwayFonts.titleSmall)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Text(item.subtitle)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
        }

        Text("Phong cách gia sư")
            .font(WordwayFonts.titleMedium)
            .foregroundColor(WordwayColors.inkPrimary)
            .padding(.top, 6)

        VStack(spacing: 8) {
            ForEach(personas, id: \.code) { item in
                let selected = draft.personaCode == item.code
                OnboardingSelectionCard(selected: selected) {
                    store.playSoundEffect(.tap)
                    WordwayHaptics.selection(enabled: hapticsEnabled)
                    draft = draft.selectingPersona(item.code)
                } content: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(item.persona.displayNameVi)
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Text(item.persona.descriptionVi)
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
        let packTitle = friendlyPackTitle(
            packId: packId,
            fallback: matchedPack?.descriptor.displayName ?? "Gói AI Tiêu chuẩn"
        )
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
                    Text("Dung lượng ~\(packSize) · Tải một lần qua Wi-Fi để hỏi từ mọi lúc không cần mạng.")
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
                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(item.progressFraction))),
                        fillColor: WordwayColors.actionOrangePrimary
                    )
                    Text("Đang tải ngầm \(item.percent)% · \(downloaded) / \(total)")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                case .verifying:
                    WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary)
                    Text("Đang xác minh toàn vẹn tệp AI...")
                        .font(WordwayFonts.labelChip)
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
                    WordwayPrimaryButton(text: "Bắt đầu ngay", icon: .forward, tone: .tangerine, action: goNext)
                case .permissions:
                    WordwayPrimaryButton(text: "Tiếp tục", icon: .forward, tone: .tangerine, action: goNext)
                    WordwayGhostButton(text: "Để sau", action: goNext)
                case .aiSetup:
                    WordwayPrimaryButton(
                        text: "Bắt đầu học ngay",
                        icon: .check,
                        tone: .success,
                        enabled: draft.canAdvance,
                        action: finishOnboarding
                    )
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
