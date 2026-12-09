import PhotosUI
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

private enum LearnHubSection: Int, CaseIterable, Identifiable {
    case collection = 0
    case review = 1
    case play = 2

    var id: Int { rawValue }

    var titleVi: String {
        switch self {
        case .collection: return "Bộ thẻ"
        case .review: return "Ôn tập"
        case .play: return "Trò chơi"
        }
    }
}

private enum ProgressWindow: Int, CaseIterable {
    case days7 = 7
    case days15 = 15
    case days30 = 30

    var labelVi: String { "\(rawValue) ngày" }

    var next: ProgressWindow {
        switch self {
        case .days7: return .days15
        case .days15: return .days30
        case .days30: return .days7
        }
    }
}

struct WordwayRootView: View {
    var store: WordwayStore
    @State private var activeTab: WordwayNavTab = .camera
    @State private var learnSection: LearnHubSection = .collection
    @State private var onboardingFlow: IosPreOnboardingAuthFlow = IosPreOnboardingAuthFlow(
        draft: IosOnboardingDraft(enableMoments: WordwayEndpointConfig.isMomentsFeatureEnabled())
    )
    @State private var isPlayImmersive: Bool = false
    @State private var isReviewCelebrating: Bool = false
    @State private var isReviewFocused: Bool = false
    @State private var isCameraSheetOpen: Bool = false
    @State private var isCameraKeyboardVisible: Bool = false
    @State private var isModalSheetPresented: Bool = false
    @State private var showCreateCardSheet: Bool = false
    @State private var showTripSheet: Bool = false
    @State private var activeDetailCardId: String? = nil
    @State private var isCardDetailModalOpen: Bool = false
    @State private var cardNoticeMessage: String? = nil
    @State private var pendingMomentCardId: String? = nil
    @State private var zoomedPhoto: (uri: String, label: String)? = nil
    private let enableMoments: Bool = WordwayEndpointConfig.isMomentsFeatureEnabled()

    private func openSettings() {
        activeTab = .settings
    }

    private func finishOnboardingToMoments() {
        let draft = onboardingFlow.draft
        let ok = store.completeOnboarding(
            targetLanguage: draft.domainTargetLanguage,
            level: draft.domainLevel,
            persona: draft.domainPersona,
            dailyGoalMinutes: draft.dailyGoalMinutes
        )
        guard ok else { return }
        onboardingFlow = onboardingFlow.dismissAuthOverlay()
        store.playSoundEffect(.lessonFanfare)
        WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
        activeTab = .moments
    }

    var body: some View {
        let isOnboardingPending = !store.learnerState.learner.onboardingCompleted
        // Derive dark-stage synchronously from activeTab == .camera so the bottom bar
        // never flashes light for 1 frame during sheet/overlay transitions (`ADR-0014`).
        let isCameraTabActive = !isOnboardingPending && activeTab == .camera
        let isCameraResultVisible = store.askState.showResultOverlay || isCameraSheetOpen
        let hideCameraBottomBar = activeTab == .camera
            && IosCameraCapturePlanner.shouldHideBottomNavBar(
                isResultVisible: isCameraResultVisible,
                isKeyboardVisible: isCameraKeyboardVisible,
                isSheetOpen: isModalSheetPresented
            )
        let hideLearnChrome = activeTab == .learn
            && (isReviewCelebrating
                || (learnSection == .review && isReviewFocused)
                || (learnSection == .play && isPlayImmersive))
        let shouldHideBottomNav =
            hideLearnChrome
            || isModalSheetPresented
            || activeDetailCardId != nil
            || isCardDetailModalOpen
            || hideCameraBottomBar
            || zoomedPhoto != nil

        ZStack(alignment: .bottom) {
            (isCameraTabActive ? WordwayColors.cameraDark : WordwayColors.sunlitCream).ignoresSafeArea()
            if isOnboardingPending {
                ZStack {
                    WordwayOnboardingView(
                        store: store,
                        draft: $onboardingFlow.draft,
                        enableMoments: enableMoments,
                        isAuthOverlayPresented: onboardingFlow.isAuthOverlayPresented,
                        onFinished: {
                            onboardingFlow = onboardingFlow.dismissAuthOverlay()
                            activeTab = .camera
                        },
                        onOpenPreOnboardingAuth: {
                            withAnimation(.easeInOut(duration: 0.22)) {
                                onboardingFlow = onboardingFlow.openAuthOverlay()
                            }
                        }
                    )

                    if onboardingFlow.isAuthOverlayPresented {
                        MomentsTabView(
                            store: store,
                            onBack: {
                                withAnimation(.easeInOut(duration: 0.22)) {
                                    onboardingFlow = onboardingFlow.dismissAuthOverlay()
                                }
                            },
                            onAuthSucceeded: {
                                finishOnboardingToMoments()
                            }
                        )
                        .transition(.move(edge: .trailing).combined(with: .opacity))
                    }
                }
            } else {
                VStack(spacing: 0) {
                    if let errorMessage = store.lastErrorMessage {
                        WordwayNoticeBanner(
                            text: errorMessage,
                            isError: true,
                            actionLabel: "Đóng",
                            onAction: { store.dismissError() }
                        )
                        .padding(.horizontal, 16)
                        .padding(.top, 8)
                    }

                    if let notice = cardNoticeMessage, activeTab == .home || activeTab == .learn {
                        WordwayNoticeBanner(
                            text: notice,
                            actionLabel: "Đóng",
                            onAction: { cardNoticeMessage = nil }
                        )
                        .padding(.horizontal, 16)
                        .padding(.top, 8)
                    }

                    Group {
                        switch activeTab {
                        case .home:
                            HomeTabView(
                                store: store,
                                onOpenSettings: { openSettings() },
                                onOpenReview: {
                                    learnSection = .review
                                    activeTab = .learn
                                },
                                onOpenCollection: {
                                    learnSection = .collection
                                    activeTab = .learn
                                },
                                onSelectCard: { card in
                                    activeDetailCardId = card.id
                                },
                                onOpenCamera: { activeTab = .camera }
                            )
                        case .learn:
                            VStack(spacing: 0) {
                                if !hideLearnChrome {
                                    LearnHubHeader(
                                        selected: $learnSection,
                                        learnerState: store.learnerState,
                                        cardsState: store.cardsState,
                                        dailyPoints: Int(store.core.cards.minigameDailyPoints()),
                                        onCreateCard: { showCreateCardSheet = true },
                                        onManageTrips: { showTripSheet = true }
                                    )
                                }
                                switch learnSection {
                                case .collection:
                                    CollectionTabView(
                                        store: store,
                                        showManualForm: $showCreateCardSheet,
                                        showTripSheet: $showTripSheet,
                                        onSelectCard: { card in
                                            activeDetailCardId = card.id
                                        },
                                        onStartReview: { learnSection = .review },
                                        onOpenCamera: { activeTab = .camera },
                                        onSheetPresentedChanged: { isModalSheetPresented = $0 }
                                    )
                                case .review:
                                    ReviewTabView(
                                        store: store,
                                        audioRecorder: store.audioRecorder,
                                        onOpenCamera: { activeTab = .camera },
                                        onOpenCreateCard: {
                                            learnSection = .collection
                                            showCreateCardSheet = true
                                        },
                                        onOpenPlay: { learnSection = .play },
                                        onCelebrationChanged: { isReviewCelebrating = $0 },
                                        onFocusedSessionChanged: { isReviewFocused = $0 },
                                        onExitReview: {
                                            isReviewFocused = false
                                            learnSection = .collection
                                        }
                                    )
                                case .play:
                                    ProgressPlayTabView(
                                        store: store,
                                        audioRecorder: store.audioRecorder,
                                        onOpenSettings: { openSettings() },
                                        onImmersiveChanged: { isPlayImmersive = $0 }
                                    )
                                }
                            }
                        case .camera:
                            AskTabView(
                                store: store,
                                cameraController: store.cameraController,
                                audioRecorder: store.audioRecorder,
                                speechRecognizer: store.speechRecognizer,
                                onOpenSettings: { openSettings() },
                                onResultsSheetOpenChanged: { isCameraSheetOpen = $0 },
                                onKeyboardVisibleChanged: { isCameraKeyboardVisible = $0 },
                                onSheetPresentedChanged: { isModalSheetPresented = $0 }
                            )
                        case .moments:
                            if enableMoments {
                                MomentsTabView(
                                    store: store,
                                    pendingShareCardId: pendingMomentCardId,
                                    onConsumedPendingShareCardId: { pendingMomentCardId = nil },
                                    onOpenCamera: { activeTab = .camera },
                                    onSheetPresentedChanged: { isModalSheetPresented = $0 }
                                )
                            } else {
                                PacksSettingsTabView(
                                    store: store,
                                    enableMoments: false,
                                    onOpenMoments: {},
                                    onSheetPresentedChanged: { isModalSheetPresented = $0 }
                                )
                            }
                        case .settings:
                            PacksSettingsTabView(
                                store: store,
                                enableMoments: enableMoments,
                                onOpenMoments: { activeTab = .moments },
                                onSheetPresentedChanged: { isModalSheetPresented = $0 }
                            )
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }

                if !shouldHideBottomNav {
                    WordwayBottomTabBar(
                        activeTab: $activeTab,
                        dueReviewCount: Int(store.cardsState.dueReviewCount),
                        enableMoments: enableMoments,
                        isDarkStage: isCameraTabActive
                    )
                }

                WordwayCardDetailOverlay(
                    store: store,
                    enableMoments: enableMoments,
                    detailCardId: $activeDetailCardId,
                    onShareCardToMoments: { cardId in
                        pendingMomentCardId = cardId
                        activeTab = .moments
                    },
                    onInspectPhoto: { uri, label in
                        zoomedPhoto = (uri: uri, label: label)
                    },
                    onNotice: { message in
                        cardNoticeMessage = message
                    },
                    onModalPresentedChanged: { open in
                        isCardDetailModalOpen = open
                    }
                )

                if let photo = zoomedPhoto {
                    WordwayPhotoZoomLightbox(photoUri: photo.uri, label: photo.label) {
                        zoomedPhoto = nil
                    }
                }
            }
        }
        .task(id: cardNoticeMessage) {
            guard let captured = cardNoticeMessage else { return }
            try? await Task.sleep(for: .milliseconds(3200))
            guard !Task.isCancelled else { return }
            if cardNoticeMessage == captured {
                cardNoticeMessage = nil
            }
        }
        .onChange(of: activeTab) { _, nextTab in
            if nextTab != .learn {
                isReviewFocused = false
                isPlayImmersive = false
            }
            if nextTab != .camera {
                isCameraKeyboardVisible = false
            }
        }
        .onChange(of: learnSection) { _, nextSection in
            if nextSection != .review {
                isReviewFocused = false
            }
            if nextSection != .play {
                isPlayImmersive = false
            }
        }
    }
}

private struct LearnHubHeader: View {
    @Binding var selected: LearnHubSection
    let learnerState: LearnerSlice
    let cardsState: CardsSlice
    let dailyPoints: Int
    var onCreateCard: () -> Void
    var onManageTrips: () -> Void

    private var subtitleText: String {
        switch selected {
        case .collection:
            if cardsState.savedCardCount > 0 {
                return "\(cardsState.savedCardCount) thẻ · Đã nhớ \(cardsState.masteredCardCount)"
            }
            if let track = learnerState.activeTrack {
                let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: track.targetLanguage)
                let levelCode = WordwayDisplayLabels.shared.levelCode(
                    targetLanguage: track.targetLanguage,
                    level: track.level
                )
                return "\(langName) · Trình độ \(levelCode)"
            }
            return "Sổ từ vựng cá nhân"
        case .review:
            let due = Int(cardsState.dueReviewCount)
            return due > 0 ? "\(due) thẻ đến hạn ôn hôm nay" : "Ôn tập giãn cách FSRS"
        case .play:
            return "Luyện nhớ từ vựng qua trò chơi"
        }
    }

    var body: some View {
        let dueCount = Int(cardsState.dueReviewCount)
        let hasActiveTrip = cardsState.activeTrip != nil

        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .center) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Học tập")
                        .font(WordwayFonts.headlineLarge)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(subtitleText)
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }
                Spacer()
                switch selected {
                case .collection:
                    HStack(spacing: 8) {
                        ZStack(alignment: .topTrailing) {
                            WordwayIconButton(
                                glyph: .flag,
                                size: 44,
                                cornerRadius: 14,
                                faceColor: hasActiveTrip ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated,
                                borderColor: hasActiveTrip ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                lipColor: hasActiveTrip ? WordwayColors.blobPeach : WordwayColors.lipNeutral,
                                tint: hasActiveTrip ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary,
                                accessibilityLabelText: "Chuyến đi",
                                action: onManageTrips
                            )
                            if hasActiveTrip {
                                Circle()
                                    .fill(WordwayColors.actionGreenPrimary)
                                    .frame(width: 10, height: 10)
                                    .overlay(Circle().stroke(WordwayColors.sunlitCream, lineWidth: 1.5))
                                    .offset(x: 2, y: -2)
                            }
                        }

                        Button(action: onCreateCard) {
                            HStack(spacing: 6) {
                                WordwayIcon(glyph: .plus, tint: WordwayColors.inkPrimary, size: 16)
                                Text("Tạo thẻ")
                                    .font(WordwayFonts.labelButton)
                                    .foregroundColor(WordwayColors.inkPrimary)
                            }
                            .padding(.horizontal, 14)
                            .frame(height: 44)
                            .background(WordwayColors.brandTangerine)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(WordwayColors.brandTangerineBorder, lineWidth: 1.5)
                            )
                            .background(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .fill(WordwayColors.brandTangerineLip)
                                    .offset(y: 3)
                            )
                            .padding(.bottom, 3)
                        }
                        .buttonStyle(.plain)
                    }
                case .review:
                    WordwayPillTag(
                        text: "Chuỗi \(learnerState.streakCount) ngày",
                        icon: .star,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                case .play:
                    WordwayPillTag(
                        text: "\(dailyPoints)/\(MinigameRound.companion.DAILY_POINTS_CAP) điểm",
                        icon: .star,
                        background: WordwayColors.sunGoldSoft,
                        foreground: WordwayColors.inkWarmBrown,
                        borderColor: WordwayColors.sunGold
                    )
                }
            }

            WordwaySegmentedBar(
                options: [
                    LearnHubSection.collection.titleVi,
                    dueCount > 0 ? "\(LearnHubSection.review.titleVi) (\(dueCount))" : LearnHubSection.review.titleVi,
                    LearnHubSection.play.titleVi,
                ],
                selectedIndex: selected.rawValue,
                onSelectIndex: { idx in
                    if let next = LearnHubSection(rawValue: idx) {
                        selected = next
                    }
                }
            )
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(WordwayColors.sunlitCream)
    }
}

struct HomeTabView: View {
    var store: WordwayStore
    var onOpenSettings: () -> Void
    var onOpenReview: () -> Void
    var onOpenCollection: () -> Void
    var onSelectCard: (Card) -> Void = { _ in }
    var onOpenCamera: () -> Void

    @State private var window: ProgressWindow = .days7

    var body: some View {
        let _ = store.cardsState.revision
        let _ = store.learnerState.streak
        let _ = store.learnerState.learner.totalXp
        let _ = store.learnerState.learner.dailyGoalMinutes
        let snap = store.core.cards.progressSnapshot()
        let recentCards = Array(
            store.core.cards.collection(
                filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
            ).prefix(6)
        )
        let savedTotal = Int(snap.savedCardsTotal)
        let mastered = Int(snap.masteredCardsCount)
        let learning = Int(snap.learningCardsCount + snap.newCardsCount)
        let windowMetric = snap.retentionForWindow(windowDays: Int32(window.rawValue))
            ?? store.core.cards.progressRetentionForWindow(windowDays: Int32(window.rawValue))
        let retentionPct = Int(windowMetric.retentionPercent)
        let activeDays = Int(windowMetric.activeLearningDays)
        let cells = snap.heatmapLast30Days
        let weeklyCells = Array(cells.suffix(7))

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: false, showCornerBlobs: true, showSparkles: false)

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    VStack(alignment: .leading, spacing: 2) {
                        HStack {
                            WordwayWordmark(fontSize: 27, showRays: false, showOrangeEmblem: true)
                            Spacer()
                        }
                        if let activeTrack = store.learnerState.activeTrack {
                            let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(
                                language: activeTrack.targetLanguage
                            )
                            let levelCode = WordwayDisplayLabels.shared.levelCode(
                                targetLanguage: activeTrack.targetLanguage,
                                level: activeTrack.level
                            )
                            Text("\(langName) · Trình độ \(levelCode)")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                    }

                    // Clean Duolingo-style top status strip: Track badge + Streak flame + Daily goal
                    HStack(spacing: 8) {
                        let trackBadge = store.learnerState.activeTrack.map {
                            WordwayDisplayLabels.shared.trackBadge(
                                targetLanguage: $0.targetLanguage,
                                level: $0.level
                            )
                        } ?? "EN · A1"
                        let isOffline = store.learnerState.processingMode == ProcessingMode.offline
                        let aiSuffix = isOffline ? "Ngoại tuyến" : "AI đám mây"

                        Button(action: onOpenSettings) {
                            HStack(spacing: 6) {
                                WordwayIcon(
                                    glyph: .globe,
                                    tint: isOffline
                                        ? WordwayColors.actionGreenPrimary
                                        : WordwayColors.actionOrangePrimary,
                                    size: 14,
                                    filled: false,
                                    strokeWidth: 1.55
                                )
                                Text("\(trackBadge) · \(aiSuffix)")
                                    .font(WordwayFonts.labelChip)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .lineLimit(1)
                            }
                            .padding(.horizontal, 11)
                            .padding(.vertical, 7)
                            .background(WordwayColors.surfaceElevated)
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                        }
                        .buttonStyle(.plain)

                        HStack(spacing: 4) {
                            WordwayFlameIcon(active: snap.streak.currentCount > 0, size: 16)
                            Text("\(snap.streak.currentCount)")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(
                                    snap.streak.currentCount > 0
                                        ? WordwayColors.actionOrangeInk
                                        : WordwayColors.inkSecondary
                                )
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(snap.streak.currentCount > 0 ? WordwayColors.heroPeachBg : WordwayColors.surfaceElevated)
                        .clipShape(Capsule())
                        .overlay(
                            Capsule().stroke(
                                snap.streak.currentCount > 0 ? WordwayColors.borderTonal : WordwayColors.borderCrisp,
                                lineWidth: 1.5
                            )
                        )
                        .accessibilityLabel("Chuỗi \(snap.streak.currentCount) ngày học")

                        Spacer(minLength: 0)

                        HStack(spacing: 5) {
                            WordwayIcon(
                                glyph: snap.dailyGoalMet ? .check : .star,
                                tint: snap.dailyGoalMet ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk,
                                size: 13,
                                filled: true
                            )
                            Text("\(snap.todayRecallsCount)/\(snap.dailyGoal.targetRecallsPerDay)")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(snap.dailyGoalMet ? WordwayColors.pamGoodInk : WordwayColors.inkPrimary)
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 7)
                        .background(snap.dailyGoalMet ? WordwayColors.actionGreenSoft : WordwayColors.sunGoldSoft)
                        .clipShape(Capsule())
                        .overlay(
                            Capsule().stroke(
                                snap.dailyGoalMet ? WordwayColors.actionGreenPrimary.opacity(0.35) : WordwayColors.sunGold,
                                lineWidth: 1.5
                            )
                        )
                        .accessibilityLabel("Mục tiêu ngày \(snap.todayRecallsCount) trên \(snap.dailyGoal.targetRecallsPerDay)")
                    }

                    WordwayCard(
                        cornerRadius: 26,
                        padding: 18,
                        background: WordwayColors.heroPeachBg,
                        borderColor: WordwayColors.borderTonal,
                        showBottomLip: true,
                        lipColor: WordwayColors.blobPeach
                    ) {
                        HStack {
                            HStack(spacing: 10) {
                                WordwayCalendarBadge(size: 34)
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("Tiến độ học")
                                        .font(WordwayFonts.titleLarge)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                    Text("Chuỗi \(snap.streak.currentCount) ngày · Kỷ lục \(snap.streak.longestCount) ngày")
                                        .font(WordwayFonts.labelNav)
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.actionGreenPrimary)
                                }
                            }
                            Spacer()
                            WordwayTonalChip(text: window.labelVi, selected: true) {
                                window = window.next
                            }
                        }

                        // Unified stat strip (single clean surface, vertical hairlines)
                        HStack(spacing: 0) {
                            HomeStatWell(value: "\(savedTotal)", label: "Từ đã lưu", accent: WordwayColors.inkPrimary)
                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 34)
                            HomeStatWell(
                                value: "\(mastered)",
                                label: "Đã nhớ",
                                accent: WordwayColors.actionGreenPrimary,
                                badgeKind: .check
                            )
                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 34)
                            HomeStatWell(
                                value: "\(learning)",
                                label: "Đang học",
                                accent: WordwayColors.actionOrangePrimary,
                                badgeKind: .sprout
                            )
                        }
                        .padding(.vertical, 10)
                        .background(WordwayColors.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))

                        HStack(alignment: .center, spacing: 10) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Hoạt động 7 ngày qua")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                WeeklyBarChartView(cells: weeklyCells)
                                let goalLine = snap.dailyGoalMet
                                    ? "Đạt mục tiêu ngày!"
                                    : "Hôm nay: \(snap.todayRecallsCount)/\(snap.dailyGoal.targetRecallsPerDay) lượt"
                                Text(goalLine)
                                    .font(WordwayFonts.labelNav)
                                    .monospacedDigit()
                                    .foregroundColor(snap.dailyGoalMet ? WordwayColors.actionGreenPrimary : WordwayColors.actionOrangeInk)
                            }
                            .frame(maxWidth: .infinity)

                            Rectangle()
                                .fill(WordwayColors.borderCrisp)
                                .frame(width: 1, height: 104)

                            VStack(alignment: .leading, spacing: 6) {
                                HStack(alignment: .center, spacing: 8) {
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("Nhớ sau \(window.labelVi)")
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.inkSecondary)
                                            .lineLimit(1)
                                        Text("\(retentionPct)%")
                                            .font(WordwayFonts.headlineLarge)
                                            .monospacedDigit()
                                            .foregroundColor(WordwayColors.inkPrimary)
                                            .lineLimit(1)
                                            .minimumScaleFactor(0.8)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    WordwayMascotView(pose: .book, height: 54, animated: false, showShadow: false)
                                        .frame(width: 54, height: 54)
                                }
                                WordwayProgressBar(
                                    progress: Double(retentionPct) / 100.0,
                                    fillColor: WordwayColors.actionGreenPrimary,
                                    height: 10
                                )
                                Text("\(activeDays)/\(window.rawValue) ngày")
                                    .font(WordwayFonts.labelNav)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .lineLimit(1)
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                        .padding(12)
                        .background(WordwayColors.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))

                        if let weak = snap.weakestTopic, weak.dueCards > 0 {
                            Button(action: onOpenReview) {
                                HStack {
                                    Text("Cần ôn lại: \(weak.topicName) · \(weak.dueCards) thẻ")
                                        .font(WordwayFonts.labelChip)
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                    Spacer()
                                    WordwayIcon(glyph: .forward, tint: WordwayColors.actionOrangeInk, size: 16)
                                }
                                .padding(.horizontal, 12)
                                .padding(.vertical, 10)
                                .background(WordwayColors.surfaceWarmActive)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            }
                            .buttonStyle(.plain)
                        }

                        let due = Int(store.cardsState.dueReviewCount)
                        WordwayPrimaryButton(
                            text: due > 0 ? "Ôn ngay · \(due) thẻ" : "Mở phiên ôn tập",
                            tone: .tangerine,
                            action: onOpenReview
                        )
                    }

                    HStack {
                        HStack(spacing: 8) {
                            WordwaySectionStarBadge()
                            Text("Vừa học gần đây")
                                .font(WordwayFonts.titleLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                        }
                        Spacer()
                        WordwayGhostButton(text: "Xem tất cả", icon: .forward, action: onOpenCollection)
                    }

                    if recentCards.isEmpty {
                        WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
                            VStack(spacing: 10) {
                                WordwayMascotView(pose: .camera, height: 108, animated: false, showShadow: true, showSparkles: false)
                                Text("Chụp vật đầu tiên quanh bạn nhé!").font(WordwayFonts.titleMedium)
                                Text("Hướng camera vào đồ vật quanh bạn để học từ vựng và lưu kèm ảnh thật.")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                WordwayPrimaryButton(text: "Mở camera hỏi ngay", icon: .camera, tone: .burntOrange, action: onOpenCamera)
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                    LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 3), spacing: 10) {
                        ForEach(recentCards, id: \.id) { card in
                            Button {
                                WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                                onSelectCard(card)
                            } label: {
                                VStack(alignment: .leading, spacing: 6) {
                                    WordwayPhotoVisual(
                                        photoUri: card.coverPhoto?.uri,
                                        label: card.term,
                                        height: 66,
                                        cornerRadius: 10
                                    )
                                    Text(card.term)
                                        .font(WordwayFonts.titleSmall)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                        .lineLimit(1)
                                    Text(card.sense ?? "Chưa có nghĩa")
                                        .font(WordwayFonts.labelNav)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .lineLimit(1)
                                }
                                .padding(8)
                                .background(WordwayColors.surfaceElevated)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                                )
                                .background(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .fill(WordwayColors.lipNeutral)
                                        .offset(y: 3)
                                )
                                .padding(.bottom, 3)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }

                let xp = snap.xpProgress
                WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                    HStack {
                        Text("Cột mốc cá nhân")
                            .font(WordwayFonts.titleLarge)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Spacer()
                        WordwayPillTag(
                            text: "Cấp \(xp.level)",
                            icon: .star,
                            background: WordwayColors.sunGoldSoft,
                            foreground: WordwayColors.inkWarmBrown,
                            borderColor: WordwayColors.sunGold
                        )
                    }

                    VStack(alignment: .leading, spacing: 8) {
                        HStack {
                            Text("Tiến trình XP")
                                .font(WordwayFonts.titleSmall)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Spacer()
                            Text("\(xp.xpIntoCurrentLevel)/\(xp.xpRequiredForNextLevel) XP")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.actionOrangeInk)
                        }
                        WordwayProgressBar(
                            progress: Double(xp.progressFraction),
                            fillColor: WordwayColors.brandTangerine,
                            height: 12
                        )
                        let activeTargetLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
                        let targetLevelCode = WordwayDisplayLabels.shared.levelCode(
                            targetLanguage: activeTargetLang,
                            level: snap.targetLevel
                        )
                        Text("Tổng \(xp.totalXp) XP · Trình độ mục tiêu \(targetLevelCode)")
                            .font(WordwayFonts.bodySmall)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .padding(12)
                    .background(WordwayColors.heroPeachBg)
                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                            .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                    )

                    VStack(spacing: 12) {
                        ForEach(Array(snap.milestones.enumerated()), id: \.element.id) { index, m in
                            if index > 0 {
                                WordwayDivider()
                            }
                            VStack(alignment: .leading, spacing: 7) {
                                HStack(spacing: 10) {
                                    ZStack {
                                        Circle()
                                            .fill(m.unlocked ? WordwayColors.actionGreenSoft : WordwayColors.heroPeachBg)
                                            .frame(width: 28, height: 28)
                                        WordwayIcon(
                                            glyph: m.unlocked ? .check : .star,
                                            tint: m.unlocked ? WordwayColors.pamGoodInk : WordwayColors.actionOrangePrimary,
                                            size: 14,
                                            filled: true
                                        )
                                    }
                                    Text(m.titleVi)
                                        .font(WordwayFonts.titleSmall)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                    Spacer()
                                    Text("\(m.currentValue)/\(m.targetValue)")
                                        .font(WordwayFonts.labelChip)
                                        .monospacedDigit()
                                        .foregroundColor(m.unlocked ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk)
                                }
                                WordwayProgressBar(
                                    progress: Double(m.progressFraction),
                                    fillColor: m.unlocked ? WordwayColors.actionGreenPrimary : WordwayColors.brandTangerine,
                                    height: 11
                                )
                            }
                            .padding(.vertical, 2)
                        }
                    }
                }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 88)
            }
        }
    }
}

private enum StatBadgeKind {
    case none
    case check
    case sprout
}

private struct HomeStatWell: View {
    let value: String
    let label: String
    let accent: Color
    var badgeKind: StatBadgeKind = .none

    var body: some View {
        VStack(spacing: 2) {
            HStack(spacing: 5) {
                Text(value)
                    .font(WordwayFonts.headlineSmall)
                    .monospacedDigit()
                    .foregroundColor(accent)
                switch badgeKind {
                case .none:
                    EmptyView()
                case .check:
                    Circle()
                        .fill(WordwayColors.brandGreen)
                        .frame(width: 20, height: 20)
                        .overlay(WordwayIcon(glyph: .check, tint: WordwayColors.inkOnDark, size: 12, strokeWidth: 2.6))
                case .sprout:
                    WordwaySproutBadge(size: 20)
                }
            }
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
                .lineLimit(1)
        }
        .frame(maxWidth: .infinity)
    }
}

private struct WeeklyBarChartView: View {
    let cells: [HeatmapCell]

    var body: some View {
        let fallbackLabels = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]
        let paddedCells: [HeatmapCell?] = {
            if cells.count >= 7 { return Array(cells.suffix(7)).map { Optional($0) } }
            return Array(repeating: nil, count: 7 - cells.count) + cells.map { Optional($0) }
        }()
        let counts: [Int] = paddedCells.map { cell in
            cell.map { Int($0.recallsCompleted + $0.cardsSaved) } ?? 0
        }
        let labels: [String] = paddedCells.enumerated().map { idx, cell in
            if let day = cell?.localDay {
                let lbl = WordwayDisplayLabels.shared.weekdayLabelVi(isoLocalDate: day)
                if !lbl.isEmpty { return lbl }
            }
            return fallbackLabels[idx]
        }
        let maxVal = max(1, counts.max() ?? 1)

        HStack(alignment: .bottom, spacing: 5) {
            ForEach(0..<7, id: \.self) { idx in
                let value = counts[idx]
                let isToday = idx == 6
                let ratio = value == 0 ? 0.22 : (0.34 + 0.66 * (Double(value) / Double(maxVal)))
                let barColor: Color = {
                    if value > 0 && isToday { return WordwayColors.brandTangerine }
                    if value > 0 { return WordwayColors.actionGreenPrimary }
                    if isToday { return WordwayColors.blobPeach }
                    return WordwayColors.borderCrisp
                }()
                VStack(spacing: 5) {
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .fill(barColor)
                        .frame(width: 12, height: CGFloat(46.0 * ratio))
                    Text(labels[idx])
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(isToday ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .frame(height: 70, alignment: .bottom)
    }
}

private enum CollectionFilterOption: String, CaseIterable, Identifiable {
    case all = "Tất cả"
    case new = "Mới"
    case learning = "Đang học"
    case mastered = "Đã nhớ"
    case incomplete = "Chưa đủ nghĩa"

    var id: String { rawValue }
}

fileprivate func wordwayMasteryBadge(for card: Card) -> (label: String, bg: Color, ink: Color) {
    if card.isIncomplete {
        return ("Chưa đủ nghĩa", WordwayColors.dangerSoft, WordwayColors.dangerInk)
    }
    if card.mastery == Mastery.mastered {
        return ("Đã nhớ", WordwayColors.actionGreenSoft, WordwayColors.pamGoodInk)
    }
    if card.mastery == Mastery.learning {
        return ("Đang học", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
    }
    return ("Mới", WordwayColors.surfaceMuted, WordwayColors.inkSecondary)
}

struct CollectionTabView: View {
    var store: WordwayStore
    @Binding var showManualForm: Bool
    @Binding var showTripSheet: Bool
    var onSelectCard: (Card) -> Void = { _ in }
    var onStartReview: () -> Void = {}
    var onOpenCamera: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var searchQuery: String = ""
    @State private var selectedFilter: CollectionFilterOption = .all
    @State private var filterByActiveTrip: Bool = false
    @State private var manualTerm: String = ""
    @State private var manualSense: String = ""
    @State private var manualTopic: String = "Đời sống"
    @State private var manualDifficulty: Difficulty = .a2
    @State private var tripNameDraft: String = ""
    @State private var tripDateDraft: String = ""
    @State private var noticeMessage: String? = nil

    private var activeFilter: CollectionFilter {
        let tripId = filterByActiveTrip ? store.cardsState.activeTrip?.id : nil
        switch selectedFilter {
        case .all:
            return CollectionFilter(tripId: tripId, topicId: nil, mastery: nil, completeness: nil)
        case .new:
            return CollectionFilter(tripId: tripId, topicId: nil, mastery: .theNew, completeness: nil)
        case .learning:
            return CollectionFilter(tripId: tripId, topicId: nil, mastery: .learning, completeness: nil)
        case .mastered:
            return CollectionFilter(tripId: tripId, topicId: nil, mastery: .mastered, completeness: nil)
        case .incomplete:
            return CollectionFilter(tripId: tripId, topicId: nil, mastery: nil, completeness: .incomplete)
        }
    }

    private func speakTerm(_ term: String, slow: Bool = false) {
        store.speakTerm(term, slow: slow)
    }

    var body: some View {
        let _ = store.cardsState.revision
        let allTrackCards = store.core.cards.collection(
            filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
        )
        let hasIncompleteCards = allTrackCards.contains { $0.isIncomplete }
        let facetCards = store.core.cards.collection(filter: activeFilter)
        let trimmedQuery = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        let cards: [Card] = trimmedQuery.isEmpty
            ? facetCards
            : facetCards.filter { card in
                card.term.localizedCaseInsensitiveContains(trimmedQuery)
                    || (card.sense ?? "").localizedCaseInsensitiveContains(trimmedQuery)
                    || (card.topic?.name ?? "").localizedCaseInsensitiveContains(trimmedQuery)
            }
        let anyModal = showManualForm || showTripSheet

        ZStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    if let msg = noticeMessage {
                        WordwayNoticeBanner(text: msg, actionLabel: "Đóng") {
                            noticeMessage = nil
                        }
                    }

                    if store.cardsState.savedCardCount == 0 {
                        WordwayCard(
                            cornerRadius: 26,
                            padding: 24,
                            background: WordwayColors.heroPeachBg,
                            borderColor: WordwayColors.borderTonal,
                            showBottomLip: true,
                            lipColor: WordwayColors.blobPeach
                        ) {
                            VStack(spacing: 12) {
                                WordwayMascotView(pose: .cards, height: 116, animated: false, showShadow: true, showSparkles: false)
                                Text("Chưa có thẻ từ vựng nào")
                                    .font(WordwayFonts.headlineSmall)
                                    .multilineTextAlignment(.center)
                                Text("Chụp đồ vật quanh bạn bằng Camera hoặc tự tạo thẻ đầu tiên.")
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                HStack(spacing: 10) {
                                    WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                                    WordwaySecondaryButton(text: "Tạo thẻ", icon: .plus, compact: true) {
                                        showManualForm = true
                                    }
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else {
                        if store.cardsState.dueReviewCount > 0 {
                            Button(action: onStartReview) {
                                HStack {
                                    HStack(spacing: 8) {
                                        WordwayIcon(glyph: .star, tint: WordwayColors.actionGreenPrimary, size: 16, filled: true)
                                        Text("\(store.cardsState.dueReviewCount) thẻ đến hạn ôn hôm nay")
                                            .font(WordwayFonts.titleSmall)
                                            .monospacedDigit()
                                            .foregroundColor(WordwayColors.pamGoodInk)
                                    }
                                    Spacer()
                                    HStack(spacing: 4) {
                                        Text("Ôn ngay")
                                            .font(WordwayFonts.labelChip)
                                            .foregroundColor(WordwayColors.actionGreenPrimary)
                                        WordwayIcon(glyph: .forward, tint: WordwayColors.actionGreenPrimary, size: 15)
                                    }
                                }
                                .padding(.horizontal, 14)
                                .padding(.vertical, 12)
                                .background(WordwayColors.heroMintBg)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(WordwayColors.actionGreenPrimary.opacity(0.35), lineWidth: 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                        }

                        VStack(spacing: 10) {
                            WordwayTextField(
                                label: "",
                                placeholder: "Tìm từ vựng, nghĩa hoặc chủ đề...",
                                text: $searchQuery,
                                leadingIcon: .search,
                                clearable: true
                            )

                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    WordwayTonalChip(
                                        text: "Tất cả (\(allTrackCards.count))",
                                        selected: selectedFilter == .all && !filterByActiveTrip
                                    ) {
                                        selectedFilter = .all
                                        filterByActiveTrip = false
                                    }
                                    if let trip = store.cardsState.activeTrip {
                                        WordwayTonalChip(
                                            text: trip.name,
                                            icon: .flag,
                                            selected: filterByActiveTrip
                                        ) {
                                            filterByActiveTrip.toggle()
                                        }
                                    }
                                    ForEach([CollectionFilterOption.new, .learning, .mastered], id: \.self) { opt in
                                        WordwayTonalChip(text: opt.rawValue, selected: selectedFilter == opt) {
                                            selectedFilter = (selectedFilter == opt) ? .all : opt
                                        }
                                    }
                                    if hasIncompleteCards {
                                        WordwayTonalChip(
                                            text: CollectionFilterOption.incomplete.rawValue,
                                            selected: selectedFilter == .incomplete
                                        ) {
                                            selectedFilter = (selectedFilter == .incomplete) ? .all : .incomplete
                                        }
                                    }
                                }
                            }
                        }

                        if cards.isEmpty {
                            WordwayCard(cornerRadius: 22, padding: 20) {
                                VStack(spacing: 10) {
                                    Text("Không có thẻ khớp bộ lọc")
                                        .font(WordwayFonts.titleMedium)
                                    Text("Thử từ khóa khác hoặc quay lại xem toàn bộ thẻ.")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .multilineTextAlignment(.center)
                                    WordwaySecondaryButton(text: "Xem tất cả thẻ", compact: true) {
                                        searchQuery = ""
                                        selectedFilter = .all
                                        filterByActiveTrip = false
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else {
                            ForEach(cards, id: \.id) { card in
                                vocabularyRow(card)
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 4)
                .padding(.bottom, 116)
            }
            .background(WordwayColors.sunlitCream)

            if showManualForm {
                WordwayBottomSheetOverlay(
                    title: "Tạo thẻ mới",
                    subtitle: "Thêm từ vựng vào bộ sưu tập và lịch ôn tập",
                    badgePose: .cards,
                    headerTint: WordwayColors.heroMintBg,
                    onDismiss: { showManualForm = false }
                ) {
                    WordwayTextField(label: "Từ vựng", placeholder: "Ví dụ: Coffee", text: $manualTerm)
                    WordwayTextField(label: "Nghĩa tiếng Việt", placeholder: "Ví dụ: Cà phê", text: $manualSense)
                    WordwayTextField(label: "Chủ đề", placeholder: "Đời sống", text: $manualTopic)
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 8) {
                            ForEach(["Đời sống", "Ẩm thực", "Du lịch", "Công việc"], id: \.self) { preset in
                                WordwayTonalChip(
                                    text: preset,
                                    selected: manualTopic.caseInsensitiveCompare(preset) == .orderedSame
                                ) {
                                    manualTopic = preset
                                }
                            }
                        }
                    }

                    let activeLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
                    let scaleName = WordwayDisplayLabels.shared.levelScaleName(targetLanguage: activeLang)
                    let difficultyOptions: [Difficulty] = [.a1, .a2, .b1, .b2, .c1, .c2]
                    VStack(alignment: .leading, spacing: 6) {
                        Text("Độ khó (\(scaleName))")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                        WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                            ForEach(difficultyOptions, id: \.name) { diff in
                                let label = WordwayDisplayLabels.shared.difficultyCode(
                                    targetLanguage: activeLang,
                                    difficulty: diff
                                )
                                WordwayTonalChip(text: label, selected: manualDifficulty == diff) {
                                    manualDifficulty = diff
                                }
                            }
                        }
                    }
                } footerContent: {
                    VStack(spacing: 0) {
                        WordwayDivider()
                        HStack(spacing: 10) {
                            WordwaySecondaryButton(text: "Hủy", compact: true) {
                                showManualForm = false
                            }
                            WordwayPrimaryButton(
                                text: "Lưu thẻ",
                                icon: .check,
                                tone: .success,
                                compact: true,
                                enabled: !manualTerm.trimmingCharacters(in: .whitespaces).isEmpty
                                    && !manualSense.trimmingCharacters(in: .whitespaces).isEmpty
                            ) {
                                let cleanTerm = manualTerm.trimmingCharacters(in: .whitespaces)
                                let outcome = store.core.cards.createManualCard(
                                    input: ManualCardInput(
                                        term: cleanTerm,
                                        sense: manualSense.trimmingCharacters(in: .whitespaces),
                                        partOfSpeech: PartOfSpeech.noun,
                                        phonetic: nil,
                                        example: nil,
                                        topicName: manualTopic.trimmingCharacters(in: .whitespaces).isEmpty ? nil : manualTopic,
                                        tripId: nil,
                                        difficulty: manualDifficulty,
                                        photoUri: nil
                                    ),
                                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                                )
                                switch onEnum(of: outcome) {
                                case .saved:
                                    store.playSoundEffect(.cardSaved)
                                    WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
                                    noticeMessage = "Đã thêm thẻ '\(cleanTerm)'."
                                    manualTerm = ""
                                    manualSense = ""
                                    showManualForm = false
                                case .failed(let failed):
                                    noticeMessage = failed.messageVi
                                }
                            }
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                    }
                }
            }

            if showTripSheet {
                tripManagementSheet()
            }
        }
        .onChange(of: showManualForm) { _, presented in
            if presented, let activeLevel = store.learnerState.activeTrack?.level {
                manualDifficulty = WordwayDisplayLabels.shared.normalizeDifficultyToken(raw: activeLevel.name) ?? .a2
            }
        }
        .onChange(of: showTripSheet) { _, presented in
            if presented && tripDateDraft.isEmpty {
                tripDateDraft = store.core.currentLocalDateIso()
            }
        }
        .task(id: noticeMessage) {
            guard let captured = noticeMessage else { return }
            try? await Task.sleep(for: .milliseconds(3200))
            guard !Task.isCancelled else { return }
            if noticeMessage == captured {
                noticeMessage = nil
            }
        }
        .onChange(of: anyModal) { _, presented in
            onSheetPresentedChanged(presented)
        }
    }

    @ViewBuilder
    private func vocabularyRow(_ card: Card) -> some View {
        let badge = wordwayMasteryBadge(for: card)
        let hasPhoto = !(card.coverPhoto?.uri ?? "").isEmpty
        let metaParts = [card.phonetic, card.topic?.name].compactMap { s -> String? in
            guard let s, !s.isEmpty else { return nil }
            return s
        }

        Button {
            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
            onSelectCard(card)
        } label: {
            WordwayCard(cornerRadius: 20, padding: 12, showBottomLip: true, lipDepth: 3) {
                HStack(spacing: 12) {
                    if hasPhoto {
                        WordwayPhotoVisual(
                            photoUri: card.coverPhoto?.uri,
                            label: card.term,
                            height: 62,
                            cornerRadius: 14
                        )
                        .frame(width: 62)
                    } else {
                        let initial = WordwayUiTextFormatters.shared.monogramInitialFor(label: card.term)
                        let mastered = card.mastery == Mastery.mastered
                        Text(initial)
                            .font(WordwayFonts.headlineSmall)
                            .foregroundColor(mastered ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk)
                            .frame(width: 56, height: 56)
                            .background(mastered ? WordwayColors.actionGreenSoft : WordwayColors.heroPeachBg)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.borderTonal, lineWidth: 1))
                    }

                    VStack(alignment: .leading, spacing: 3) {
                        HStack(spacing: 8) {
                            Text(card.term)
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                                .lineLimit(1)
                            WordwayPillTag(
                                text: badge.label,
                                background: badge.bg,
                                foreground: badge.ink,
                                borderColor: nil
                            )
                        }
                        Text(card.sense ?? "Chưa có nghĩa")
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkSecondary)
                            .lineLimit(1)
                        if !metaParts.isEmpty {
                            Text(metaParts.joined(separator: " · "))
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkTertiary)
                                .lineLimit(1)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    WordwayIconButton(
                        glyph: .speaker,
                        size: 44,
                        cornerRadius: 14,
                        faceColor: WordwayColors.surfaceTonal,
                        borderColor: WordwayColors.borderTonal,
                        lipColor: WordwayColors.borderCrisp,
                        tint: WordwayColors.actionOrangeInk,
                        isActive: store.isTermSpeaking(card.term, slow: false),
                        accessibilityLabelText: "Nghe phát âm"
                    ) {
                        speakTerm(card.term, slow: false)
                    }
                }
            }
        }
        .buttonStyle(.plain)
    }

    @ViewBuilder
    private func tripManagementSheet() -> some View {
        let trips = store.core.cards.trips()
        WordwayBottomSheetOverlay(
            title: "Chuyến đi",
            subtitle: "Gom các từ vựng mới chụp theo từng chuyến đi của bạn",
            badgePose: .explore,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { showTripSheet = false }
        ) {
            if !trips.isEmpty {
                Text("Chuyến đi hiện có").font(WordwayFonts.titleSmall)
                ForEach(trips, id: \.id) { trip in
                    let isCurrent = store.cardsState.activeTrip?.id == trip.id
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(trip.name).font(WordwayFonts.titleSmall)
                            Text(isCurrent ? "Đang bật · \(trip.startDate)" : trip.startDate)
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(isCurrent ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                        }
                        Spacer()
                        WordwayTonalChip(text: isCurrent ? "Tắt" : "Bật", selected: isCurrent) {
                            switch onEnum(of: store.core.cards.setTripActive(tripId: trip.id, active: !isCurrent)) {
                            case .succeeded:
                                if isCurrent { filterByActiveTrip = false }
                            case .failed(let failed):
                                noticeMessage = failed.messageVi
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.vertical, 10)
                    .background(isCurrent ? WordwayColors.heroPeachBg : WordwayColors.canvasCream)
                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                }
                WordwayDivider()
            }
            Text("Tạo chuyến đi mới").font(WordwayFonts.titleSmall)
            WordwayTextField(label: "Tên chuyến đi", placeholder: "Ví dụ: Đà Lạt cuối tuần", text: $tripNameDraft)
            WordwayTextField(label: "Ngày bắt đầu", placeholder: store.core.currentLocalDateIso(), text: $tripDateDraft)
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                HStack(spacing: 10) {
                    WordwaySecondaryButton(text: "Đóng", compact: true) {
                        showTripSheet = false
                    }
                    WordwayPrimaryButton(
                        text: "Tạo & bật",
                        icon: .flag,
                        tone: .burntOrange,
                        compact: true,
                        enabled: !tripNameDraft.trimmingCharacters(in: .whitespaces).isEmpty
                    ) {
                        let dateVal = tripDateDraft.trimmingCharacters(in: .whitespaces)
                        let outcome = store.core.cards.createTrip(
                            name: tripNameDraft.trimmingCharacters(in: .whitespaces),
                            startDate: dateVal.isEmpty ? store.core.currentLocalDateIso() : dateVal,
                            endDate: nil,
                            activate: true
                        )
                        switch onEnum(of: outcome) {
                        case .succeeded(let succeeded):
                            noticeMessage = "Đã bật chuyến đi '\(succeeded.trip.name)'."
                            tripNameDraft = ""
                            showTripSheet = false
                        case .failed(let failed):
                            noticeMessage = failed.messageVi
                        }
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }
}

/// Shared Card Detail + Photo/ObjectSticker Editor + Delete Confirmation host mounted at root
/// so tapping a Card in either Home ("Vừa học gần đây") or Collection opens CardDetailSheet directly.
private struct WordwayCardDetailOverlay: View {
    var store: WordwayStore
    var enableMoments: Bool
    @Binding var detailCardId: String?
    var onShareCardToMoments: (String) -> Void
    var onInspectPhoto: (String, String) -> Void
    var onNotice: (String) -> Void
    var onModalPresentedChanged: (Bool) -> Void

    @State private var photoEditCardId: String? = nil
    @State private var cropTargetCardId: String? = nil
    @State private var cropSourcePhotoUri: String? = nil
    @State private var cardPickedPhotoItem: PhotosPickerItem? = nil
    @State private var showCardCameraPicker: Bool = false
    @State private var cameraCaptureTargetCardId: String? = nil
    @State private var isPreparingCardPhoto: Bool = false
    @State private var cardPendingDelete: Card? = nil

    private func isEditableLocalPhotoUri(_ raw: String?) -> Bool {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else {
            return false
        }
        let lower = trimmed.lowercased()
        if lower.hasPrefix("demo://") || lower.hasPrefix("https://") || lower.hasPrefix("http://") {
            return false
        }
        if let url = URL(string: trimmed), url.isFileURL {
            return FileManager.default.fileExists(atPath: url.path)
        }
        return FileManager.default.fileExists(atPath: trimmed)
    }

    private func applyUpdatedCardPhoto(cardId: String, newUri: String, isSticker: Bool) {
        let outcome = store.core.cards.addPhotoToCard(
            cardId: cardId,
            uri: newUri,
            setAsCover: true
        )
        switch onEnum(of: outcome) {
        case .succeeded:
            store.playSoundEffect(.cardSaved)
            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
            onNotice(
                isSticker
                    ? "Đã cập nhật nhãn dán vật thể cho thẻ."
                    : "Đã cập nhật ảnh mới cho thẻ."
            )
        case .failed(let failed):
            onNotice(failed.messageVi)
        }
        cropSourcePhotoUri = nil
        cropTargetCardId = nil
    }

    var body: some View {
        let _ = store.cardsState.revision
        let detailCard: Card? = detailCardId.flatMap { store.core.cards.card(cardId: $0) }
        let photoEditCard: Card? = photoEditCardId.flatMap { store.core.cards.card(cardId: $0) }
        let anyModalOpen = detailCard != nil
            || photoEditCard != nil
            || cropSourcePhotoUri != nil
            || showCardCameraPicker
            || cardPendingDelete != nil

        ZStack {
            if let card = detailCard {
                cardDetailSheet(card)
            }

            if let card = photoEditCard {
                cardPhotoSourceSheet(card)
            }

            if let srcUri = cropSourcePhotoUri, let targetCardId = cropTargetCardId {
                WordwayPhotoCropSheet(
                    sourcePhotoUri: srcUri,
                    batterySaver: store.learnerState.learner.batterySaver,
                    onApplyCroppedUri: { croppedUri in
                        applyUpdatedCardPhoto(cardId: targetCardId, newUri: croppedUri, isSticker: false)
                    },
                    onApplyStickerUri: { stickerUri in
                        applyUpdatedCardPhoto(cardId: targetCardId, newUri: stickerUri, isSticker: true)
                    },
                    onDismiss: {
                        cropSourcePhotoUri = nil
                        cropTargetCardId = nil
                    }
                )
            }

            if let target = cardPendingDelete {
                WordwayDialogOverlay(
                    title: "Xóa thẻ '\(target.term)'?",
                    message: "Thẻ từ vựng và lịch ôn tập của từ này sẽ bị xóa khỏi bộ sưu tập.",
                    confirmText: "Xóa thẻ",
                    confirmTone: .danger,
                    dismissText: "Giữ lại",
                    headerTint: WordwayColors.dangerSoft,
                    onConfirm: {
                        switch onEnum(of: store.core.cards.deleteCard(cardId: target.id)) {
                        case .deleted:
                            onNotice("Đã xóa thẻ '\(target.term)'.")
                        case .failed(let failed):
                            onNotice(failed.messageVi)
                        }
                        cardPendingDelete = nil
                    },
                    onDismiss: { cardPendingDelete = nil }
                )
            }
        }
        .onChange(of: anyModalOpen) { _, open in
            onModalPresentedChanged(open)
        }
        .onChange(of: cardPickedPhotoItem) { _, newItem in
            guard let newItem else { return }
            let targetCardId = photoEditCardId ?? detailCardId
            let batterySaver = store.learnerState.learner.batterySaver
            isPreparingCardPhoto = true
            Task {
                var savedUri: String? = nil
                if let data = try? await newItem.loadTransferable(type: Data.self) {
                    #if canImport(UIKit)
                    savedUri = await Task.detached(priority: .userInitiated) {
                        guard let uiImage = UIImage(data: data),
                              let savedUrl = IosPhotoCompressor.compressAndStripExif(
                                  image: uiImage,
                                  batterySaver: batterySaver
                              ) else {
                            return nil
                        }
                        return savedUrl.absoluteString
                    }.value
                    #endif
                }
                await MainActor.run {
                    defer {
                        isPreparingCardPhoto = false
                        cardPickedPhotoItem = nil
                    }
                    guard let savedUri, let targetCardId else {
                        onNotice("Không đọc được ảnh vừa chọn. Hãy thử ảnh khác.")
                        return
                    }
                    photoEditCardId = nil
                    cropTargetCardId = targetCardId
                    cropSourcePhotoUri = savedUri
                }
            }
        }
        #if canImport(UIKit)
        .fullScreenCover(isPresented: $showCardCameraPicker) {
            IosCardCameraPickerView(
                onCapture: { capturedImage in
                    let targetCardId = cameraCaptureTargetCardId ?? detailCardId
                    let batterySaver = store.learnerState.learner.batterySaver
                    showCardCameraPicker = false
                    isPreparingCardPhoto = true
                    Task {
                        let savedUri: String? = await Task.detached(priority: .userInitiated) {
                            IosPhotoCompressor.compressAndStripExif(
                                image: capturedImage,
                                batterySaver: batterySaver
                            )?.absoluteString
                        }.value
                        await MainActor.run {
                            defer {
                                isPreparingCardPhoto = false
                                cameraCaptureTargetCardId = nil
                            }
                            guard let savedUri, let targetCardId else {
                                onNotice("Không thể lưu ảnh vừa chụp. Vui lòng thử lại.")
                                return
                            }
                            cropTargetCardId = targetCardId
                            cropSourcePhotoUri = savedUri
                        }
                    }
                },
                onCancel: {
                    showCardCameraPicker = false
                    cameraCaptureTargetCardId = nil
                }
            )
            .ignoresSafeArea()
        }
        #endif
    }

    @ViewBuilder
    private func cardDetailSheet(_ card: Card) -> some View {
        let badge = wordwayMasteryBadge(for: card)
        let coverUri = card.coverPhoto?.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasZoomablePhoto: Bool = {
            guard let uri = coverUri, !uri.isEmpty else { return false }
            return !uri.lowercased().hasPrefix("demo://")
        }()
        let partOfSpeechLabel = WordwayDisplayLabels.shared.partOfSpeechVi(partOfSpeech: card.partOfSpeech)
        let attachedTripName = card.tripId.flatMap { tid in
            store.core.cards.trips().first { $0.id == tid }?.name
        }
        let canShareDirectMoment = card.isEligibleForDirectMoment && enableMoments

        WordwayBottomSheetOverlay(
            title: "Chi tiết thẻ",
            subtitle: card.topic?.name,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { detailCardId = nil }
        ) {
            HStack(alignment: .top, spacing: 14) {
                VStack(spacing: 6) {
                    if hasZoomablePhoto, let uri = coverUri {
                        Button {
                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                            onInspectPhoto(uri, card.term)
                        } label: {
                            ZStack(alignment: .bottomTrailing) {
                                WordwayPhotoVisual(photoUri: uri, label: card.term, height: 96, cornerRadius: 20)
                                    .frame(width: 96, height: 96)
                                WordwayIcon(glyph: .search, tint: WordwayColors.inkOnDark, size: 12)
                                    .frame(width: 24, height: 24)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(Circle())
                                    .overlay(Circle().stroke(WordwayColors.surfaceElevated, lineWidth: 1.5))
                                    .padding(5)
                            }
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Phóng to ảnh của \(card.term)")
                    } else {
                        WordwayPhotoVisual(photoUri: nil, label: card.term, height: 96, cornerRadius: 20)
                            .frame(width: 96, height: 96)
                    }

                    Button {
                        WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                        photoEditCardId = card.id
                    } label: {
                        HStack(spacing: 4) {
                            WordwayIcon(glyph: .edit, tint: WordwayColors.actionOrangeInk, size: 12)
                            Text(isPreparingCardPhoto ? "Đang mở..." : "Đổi ảnh")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.actionOrangeInk)
                        }
                        .frame(width: 96, height: 34)
                        .background(WordwayColors.surfaceTonal)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(WordwayColors.borderTonal, lineWidth: 1.2))
                    }
                    .buttonStyle(.plain)
                    .disabled(isPreparingCardPhoto)
                    .accessibilityLabel("Đổi ảnh hoặc tách nhãn dán vật thể cho \(card.term)")
                }

                VStack(alignment: .leading, spacing: 6) {
                    Text(card.term)
                        .font(WordwayFonts.headlineSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .lineLimit(2)

                    if let phonetic = card.phonetic, !phonetic.isEmpty {
                        Text(phonetic)
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkTertiary)
                            .lineLimit(1)
                    }

                    WordwayWrapLayout(horizontalSpacing: 6, verticalSpacing: 6) {
                        WordwayPillTag(
                            text: partOfSpeechLabel,
                            background: WordwayColors.surfaceTonal,
                            foreground: WordwayColors.inkSecondary,
                            borderColor: WordwayColors.borderCrisp
                        )
                        if let difficulty = card.difficulty {
                            let cardTargetLang = store.learnerState.tracks
                                .first(where: { $0.id == card.trackId })?.targetLanguage
                                ?? store.learnerState.activeTrack?.targetLanguage
                                ?? TargetLanguageCode.en
                            let difficultyLabel = WordwayDisplayLabels.shared.difficultyCode(
                                targetLanguage: cardTargetLang,
                                difficulty: difficulty
                            )
                            WordwayPillTag(
                                text: difficultyLabel,
                                background: WordwayColors.surfaceWarmActive,
                                foreground: WordwayColors.actionOrangeInk,
                                borderColor: nil
                            )
                        }
                        WordwayPillTag(
                            text: badge.label,
                            background: badge.bg,
                            foreground: badge.ink,
                            borderColor: nil
                        )
                    }

                    let isCardSpeakingNormal = store.isTermSpeaking(card.term, slow: false)
                    let isCardSpeakingSlow = store.isTermSpeaking(card.term, slow: true)
                    HStack(spacing: 8) {
                        Button {
                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                            store.speakTerm(card.term, slow: false)
                        } label: {
                            HStack(spacing: 5) {
                                WordwayIcon(glyph: .speaker, tint: WordwayColors.inkPrimary, size: 15)
                                Text("Nghe")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkPrimary)
                            }
                            .padding(.horizontal, 12)
                            .frame(minHeight: 38)
                            .background(WordwayColors.brandTangerine)
                            .clipShape(Capsule())
                            .overlay(
                                Capsule().stroke(
                                    isCardSpeakingNormal ? WordwayColors.actionOrangePrimary : WordwayColors.brandTangerineBorder,
                                    lineWidth: isCardSpeakingNormal ? 2 : 1.2
                                )
                            )
                            .overlay(
                                WordwayTtsPulseRing(
                                    active: isCardSpeakingNormal,
                                    shape: Capsule(),
                                    tint: WordwayColors.actionOrangePrimary
                                )
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Nghe phát âm chuẩn")

                        Button {
                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                            store.speakTerm(card.term, slow: true)
                        } label: {
                            HStack(spacing: 5) {
                                WordwayTurtleGlyph(width: 20, height: 13)
                                Text("0.75x")
                                    .font(WordwayFonts.labelChip)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkWarmBrown)
                            }
                            .padding(.horizontal, 11)
                            .frame(minHeight: 38)
                            .background(isCardSpeakingSlow ? WordwayColors.surfaceWarmActive : WordwayColors.surfaceTonal)
                            .clipShape(Capsule())
                            .overlay(
                                Capsule().stroke(
                                    isCardSpeakingSlow ? WordwayColors.actionOrangePrimary : WordwayColors.borderTonal,
                                    lineWidth: isCardSpeakingSlow ? 2 : 1.2
                                )
                            )
                            .overlay(
                                WordwayTtsPulseRing(
                                    active: isCardSpeakingSlow,
                                    shape: Capsule(),
                                    tint: WordwayColors.actionOrangePrimary
                                )
                            )
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Nghe phát âm chậm 0.75x")
                    }
                    .padding(.top, 2)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }

            VStack(alignment: .leading, spacing: 4) {
                Text("Nghĩa")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkTertiary)
                Text(card.sense ?? "Chưa có nghĩa")
                    .font(WordwayFonts.titleLarge)
                    .foregroundColor(WordwayColors.inkPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(WordwayColors.canvasCream)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1))

            if let ex = card.example {
                HStack(alignment: .top, spacing: 10) {
                    RoundedRectangle(cornerRadius: 2, style: .continuous)
                        .fill(WordwayColors.brandTangerine)
                        .frame(width: 4)
                    VStack(alignment: .leading, spacing: 4) {
                        Text("Ví dụ")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkTertiary)
                        Text(ex.target)
                            .font(WordwayFonts.bodyLarge)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Text(ex.native)
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
                .padding(14)
                .background(WordwayColors.canvasCream)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(WordwayColors.borderCrisp, lineWidth: 1))
            }

            VStack(alignment: .leading, spacing: 8) {
                Text("Tiến độ ôn tập FSRS")
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(WordwayColors.inkTertiary)
                HStack(spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(card.schedule.totalRecalls) lượt")
                            .font(WordwayFonts.titleSmall)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkPrimary)
                        Text("Đã ôn tập")
                            .font(WordwayFonts.labelNav)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)

                    Rectangle()
                        .fill(WordwayColors.borderCrisp)
                        .frame(width: 1, height: 28)

                    VStack(alignment: .leading, spacing: 2) {
                        let intervalText = card.schedule.intervalDays > 0
                            ? "\(card.schedule.intervalDays) ngày"
                            : "Hôm nay"
                        Text(intervalText)
                            .font(WordwayFonts.titleSmall)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.actionGreenPrimary)
                        Text("Chu kỳ nhớ")
                            .font(WordwayFonts.labelNav)
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }

                // Topic is already displayed in the sheet header subtitle; only show optional Trip pill here.
                if let tripName = attachedTripName, !tripName.isEmpty {
                    WordwayPillTag(
                        text: tripName,
                        icon: .flag,
                        background: WordwayColors.heroPeachBg,
                        foreground: WordwayColors.actionOrangeInk,
                        borderColor: WordwayColors.borderTonal
                    )
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(14)
            .background(WordwayColors.surfaceTonal.opacity(0.65))
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(WordwayColors.borderTonal, lineWidth: 1))
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                HStack(spacing: 12) {
                    WordwayGhostButton(text: "Xóa thẻ", icon: .trash, isDanger: true) {
                        detailCardId = nil
                        cardPendingDelete = card
                    }
                    Spacer()
                    if canShareDirectMoment {
                        WordwayPrimaryButton(text: "Gửi bạn", icon: .share, tone: .burntOrange, compact: true) {
                            detailCardId = nil
                            onShareCardToMoments(card.id)
                        }
                        .frame(width: 148)
                    } else {
                        WordwaySecondaryButton(text: "Đóng", compact: true) {
                            detailCardId = nil
                        }
                        .frame(width: 116)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }

    @ViewBuilder
    private func cardPhotoSourceSheet(_ card: Card) -> some View {
        let existingCoverUri = card.coverPhoto?.uri.trimmingCharacters(in: .whitespacesAndNewlines)
        let canEditCurrent = isEditableLocalPhotoUri(existingCoverUri)
        #if canImport(UIKit)
        let isCameraAvailable = UIImagePickerController.isSourceTypeAvailable(.camera)
        #else
        let isCameraAvailable = false
        #endif

        WordwayBottomSheetOverlay(
            title: "Đổi ảnh thẻ",
            subtitle: card.term,
            badgePose: .camera,
            headerTint: WordwayColors.heroPeachBg,
            onDismiss: { photoEditCardId = nil }
        ) {
            if canEditCurrent, let currentUri = existingCoverUri {
                Button {
                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                    photoEditCardId = nil
                    cropTargetCardId = card.id
                    cropSourcePhotoUri = currentUri
                } label: {
                    cardPhotoOptionRow(
                        icon: .sparkle,
                        title: "Cắt lại / tách nhãn dán ảnh hiện tại",
                        subtitle: "Căn chỉnh lại khung tròn hoặc tách nền nhãn dán vật thể",
                        accentTint: WordwayColors.actionOrangePrimary,
                        accentBg: WordwayColors.heroPeachBg
                    )
                }
                .buttonStyle(.plain)
            }

            PhotosPicker(selection: $cardPickedPhotoItem, matching: .images, photoLibrary: .shared()) {
                cardPhotoOptionRow(
                    icon: .photo,
                    title: "Chọn ảnh từ Thư viện",
                    subtitle: "Chọn ảnh trên máy để cắt ảnh tròn hoặc tách nhãn dán",
                    accentTint: WordwayColors.actionGreenPrimary,
                    accentBg: WordwayColors.heroMintBg
                )
            }
            .buttonStyle(.plain)

            if isCameraAvailable {
                Button {
                    WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                    photoEditCardId = nil
                    cameraCaptureTargetCardId = card.id
                    showCardCameraPicker = true
                } label: {
                    cardPhotoOptionRow(
                        icon: .camera,
                        title: "Chụp ảnh mới",
                        subtitle: "Chụp đồ vật bằng camera rồi cắt ảnh hoặc tách nhãn dán",
                        accentTint: WordwayColors.accentBlueInk,
                        accentBg: WordwayColors.accentBlueSoft
                    )
                }
                .buttonStyle(.plain)
            }
        } footerContent: {
            VStack(spacing: 0) {
                WordwayDivider()
                WordwaySecondaryButton(text: "Hủy", compact: true) {
                    photoEditCardId = nil
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 14)
            }
        }
    }

    @ViewBuilder
    private func cardPhotoOptionRow(
        icon: WordwayIconGlyph,
        title: String,
        subtitle: String,
        accentTint: Color,
        accentBg: Color
    ) -> some View {
        HStack(spacing: 12) {
            ZStack {
                Circle()
                    .fill(accentBg)
                    .frame(width: 44, height: 44)
                WordwayIcon(glyph: icon, tint: accentTint, size: 20)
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
            WordwayIcon(glyph: .forward, tint: WordwayColors.inkTertiary, size: 15)
        }
        .padding(14)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }
}

struct ReviewTabView: View {
    var store: WordwayStore
    var audioRecorder: IosAudioRecorderAdapter
    var onOpenCamera: () -> Void = {}
    var onOpenCreateCard: () -> Void = {}
    var onOpenPlay: () -> Void = {}
    var onCelebrationChanged: (Bool) -> Void = { _ in }
    var onFocusedSessionChanged: (Bool) -> Void = { _ in }
    var onExitReview: () -> Void = {}
    @State private var revealed: Bool = false
    @State private var showOfflineWordCheck: Bool = false
    @State private var reviewedInSession: Int = 0
    @State private var passedInSession: Int = 0
    @State private var consecutiveCorrect: Int = 0
    @State private var sessionStartedAt: Date? = nil
    @State private var completedSummary: LearningSessionSummary? = nil
    @State private var wordCheckInput: String = ""
    @State private var pronunciationMessage: String?
    @State private var pamBandFeedback: PronunciationFeedbackBandEvaluated? = nil
    @State private var isRecordingPronunciation: Bool = false
    @State private var pronunciationTimerTask: Task<Void, Never>? = nil

    private func speakTerm(_ term: String, slow: Bool) {
        store.speakTerm(term, slow: slow)
    }

    private func cancelPronunciationCapture() {
        pronunciationTimerTask?.cancel()
        pronunciationTimerTask = nil
        isRecordingPronunciation = false
        store.setMicrophoneDucking(false)
        audioRecorder.cancelAndRelease()
    }

    private func handlePronunciationCapture(cardId: String) {
        if isRecordingPronunciation {
            pronunciationTimerTask?.cancel()
            pronunciationTimerTask = nil
            isRecordingPronunciation = false
            store.setMicrophoneDucking(false)
            let rec = audioRecorder.stopRecording()
            guard let uri = rec.audioUri, !uri.isEmpty else {
                pronunciationMessage = "Chưa thu được âm thanh từ micro. Hãy nói rõ gần micro và thử lại."
                return
            }
            Task {
                await evaluatePronunciation(cardId: cardId, audioUri: uri)
            }
            return
        }

        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { _ in
                Task { @MainActor in
                    beginOrFallbackCapture(cardId: cardId)
                }
            }
        } else {
            beginOrFallbackCapture(cardId: cardId)
        }
    }

    private func beginOrFallbackCapture(cardId: String) {
        store.setMicrophoneDucking(true)
        let startedLive = audioRecorder.startRecording()
        if startedLive {
            isRecordingPronunciation = true
            pronunciationMessage = "Đang ghi âm phát âm... Chạm lại để chấm ngay."
            pronunciationTimerTask?.cancel()
            pronunciationTimerTask = Task {
                try? await Task.sleep(for: .milliseconds(2400))
                guard !Task.isCancelled else { return }
                if isRecordingPronunciation {
                    isRecordingPronunciation = false
                    store.setMicrophoneDucking(false)
                    let rec = audioRecorder.stopRecording()
                    guard let uri = rec.audioUri, !uri.isEmpty else {
                        pronunciationMessage = "Chưa thu được âm thanh từ micro. Hãy thử ghi âm lại."
                        return
                    }
                    await evaluatePronunciation(cardId: cardId, audioUri: uri)
                }
            }
        } else {
            store.setMicrophoneDucking(false)
            pronunciationMessage = "Không mở được micro để ghi âm. Hãy kiểm tra quyền micro rồi thử lại."
        }
    }

    private func evaluatePronunciation(cardId: String, audioUri: String) async {
        pamBandFeedback = nil
        guard let fb = await store.evaluateCardPronunciation(cardId: cardId, audioUri: audioUri) else {
            pronunciationMessage = "Chưa chấm được phát âm. Thử đọc lại nhé."
            return
        }
        switch onEnum(of: fb) {
        case .bandEvaluated(let bandFb):
            pamBandFeedback = bandFb
            pronunciationMessage = nil
        case .wrongWordSpoken(let wrong):
            pronunciationMessage = wrong.messageVi
        case .audioQualityRejected(let quality):
            pronunciationMessage = quality.messageVi
        case .outOfLexicon(let ool):
            pronunciationMessage = ool.messageVi
        case .languageNotCalibrated(let notCal):
            pronunciationMessage = notCal.messageVi
        case .offlinePamUnavailable(let offline):
            pronunciationMessage = offline.messageVi
        }
    }

    private func recordReviewOutcome(cardId: String, passed: Bool) {
        cancelPronunciationCapture()
        if sessionStartedAt == nil { sessionStartedAt = Date() }
        switch onEnum(of: store.core.cards.recordRecall(
            cardId: cardId,
            source: RecallSource.review,
            passed: passed
        )) {
        case .recorded:
            break
        case .failed(let failed):
            store.lastErrorMessage = failed.messageVi
        }
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        if passed {
            passedInSession += 1
            consecutiveCorrect += 1
            store.playCorrectStreakSound(consecutiveCorrect: consecutiveCorrect)
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            consecutiveCorrect = 0
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
        }
        reviewedInSession += 1
        revealed = false
        showOfflineWordCheck = false
        wordCheckInput = ""
        pamBandFeedback = nil
        pronunciationMessage = nil
        if store.core.cards.reviewQueue(limit: nil).isEmpty && reviewedInSession > 0 {
            let elapsed = max(1, Int(Date().timeIntervalSince(sessionStartedAt ?? Date())))
            completedSummary = store.core.cards.completeReviewSession(
                reviewedCount: Int32(reviewedInSession),
                passedCount: Int32(passedInSession),
                elapsedSeconds: Int32(elapsed)
            )
            onCelebrationChanged(true)
        }
    }

    var body: some View {
        let _ = store.cardsState.revision
        let queue = store.core.cards.reviewQueue(limit: nil)
        let capability = store.cardsState.pronunciationCapability
        let sessionTotal = max(1, reviewedInSession + queue.count)
        let isFocusedReviewSession = completedSummary == nil && !queue.isEmpty

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            if let summary = completedSummary {
                WordwayCompletionCelebrationView(
                    store: store,
                    summary: summary,
                    primaryButtonTitle: "Tiếp tục",
                    onContinue: {
                        completedSummary = nil
                        reviewedInSession = 0
                        passedInSession = 0
                        consecutiveCorrect = 0
                        sessionStartedAt = nil
                        onCelebrationChanged(false)
                    }
                )
            } else if let card = queue.first {
                VStack(spacing: 0) {
                    // Focused Duolingo review header: × exit + glossy 3D progress bar + counter
                    HStack(spacing: 12) {
                        WordwayIconButton(
                            glyph: .close,
                            size: 42,
                            cornerRadius: 14,
                            faceColor: WordwayColors.surfaceElevated,
                            borderColor: WordwayColors.borderCrisp,
                            lipColor: WordwayColors.lipNeutral,
                            tint: WordwayColors.inkSecondary,
                            accessibilityLabelText: "Thoát phiên ôn tập"
                        ) {
                            cancelPronunciationCapture()
                            onExitReview()
                        }
                        WordwayProgressBar(
                            progress: Double(reviewedInSession) / Double(sessionTotal),
                            fillColor: WordwayColors.actionGreenPrimary,
                            height: 14
                        )
                        Text("\(reviewedInSession)/\(sessionTotal)")
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                            .frame(minWidth: 36, alignment: .trailing)
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)
                    .padding(.bottom, 10)

                    let hasCardPhoto = !(card.coverPhoto?.uri ?? "").isEmpty
                    GeometryReader { canvasGeo in
                        ScrollView {
                            VStack(spacing: 0) {
                                Spacer(minLength: 16)
                                WordwayCard(cornerRadius: 26, padding: 20, showBottomLip: true, lipDepth: 4) {
                            HStack {
                                WordwayPillTag(
                                    text: card.topic?.name ?? "Ôn tập",
                                    background: WordwayColors.surfaceTonal,
                                    foreground: WordwayColors.actionOrangeInk,
                                    borderColor: nil
                                )
                                Spacer()
                                let masteryVi = card.mastery == Mastery.mastered ? "Đã nhớ" : (card.mastery == Mastery.learning ? "Đang học" : "Mới")
                                WordwayPillTag(
                                    text: masteryVi,
                                    background: WordwayColors.actionGreenSoft,
                                    foreground: WordwayColors.pamGoodInk,
                                    borderColor: nil
                                )
                            }

                            if hasCardPhoto, let uri = card.coverPhoto?.uri {
                                WordwayPhotoVisual(
                                    photoUri: uri,
                                    label: card.term,
                                    height: 176,
                                    cornerRadius: 16
                                )
                            }

                            if !revealed && !hasCardPhoto {
                                VStack(spacing: 14) {
                                    Text(card.term)
                                        .font(WordwayFonts.displayMetric)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                        .multilineTextAlignment(.center)
                                    HStack(spacing: 10) {
                                        WordwayIconButton(
                                            glyph: .speaker,
                                            size: 46,
                                            cornerRadius: 15,
                                            faceColor: WordwayColors.surfaceTonal,
                                            borderColor: WordwayColors.borderTonal,
                                            lipColor: WordwayColors.borderCrisp,
                                            tint: WordwayColors.actionOrangeInk,
                                            isActive: store.isTermSpeaking(card.term, slow: false),
                                            accessibilityLabelText: "Nghe mẫu"
                                        ) {
                                            speakTerm(card.term, slow: false)
                                        }
                                        WordwayTurtleSlowButton(
                                            compact: true,
                                            isActive: store.isTermSpeaking(card.term, slow: true)
                                        ) {
                                            speakTerm(card.term, slow: true)
                                        }
                                    }
                                }
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 22)

                                Text("Chạm vào thẻ để xem đáp án")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkTertiary)
                                    .frame(maxWidth: .infinity)
                            } else {
                                HStack(alignment: .center, spacing: 10) {
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(card.term)
                                            .font(WordwayFonts.headlineLarge)
                                            .foregroundColor(WordwayColors.inkPrimary)
                                        if revealed, let phonetic = card.phonetic, !phonetic.isEmpty {
                                            Text(phonetic)
                                                .font(WordwayFonts.bodyMedium)
                                                .foregroundColor(WordwayColors.inkTertiary)
                                        }
                                    }
                                    Spacer()
                                    WordwayIconButton(
                                        glyph: .speaker,
                                        size: 44,
                                        cornerRadius: 14,
                                        faceColor: WordwayColors.surfaceTonal,
                                        borderColor: WordwayColors.borderTonal,
                                        lipColor: WordwayColors.borderCrisp,
                                        tint: WordwayColors.actionOrangeInk,
                                        isActive: store.isTermSpeaking(card.term, slow: false),
                                        accessibilityLabelText: "Nghe mẫu"
                                    ) {
                                        speakTerm(card.term, slow: false)
                                    }
                                    WordwayTurtleSlowButton(
                                        compact: true,
                                        isActive: store.isTermSpeaking(card.term, slow: true)
                                    ) {
                                        speakTerm(card.term, slow: true)
                                    }
                                }

                                if !revealed {
                                    Text("Chạm vào thẻ để xem đáp án")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkTertiary)
                                }
                            }

                            if revealed {
                                WordwayDivider()
                                VStack(alignment: .leading, spacing: 6) {
                                    Text(card.sense ?? "").font(WordwayFonts.titleLarge)
                                    if let example = card.example {
                                        Text(example.target).font(WordwayFonts.bodyLarge)
                                        Text(example.native)
                                            .font(WordwayFonts.bodyMedium)
                                            .foregroundColor(WordwayColors.inkSecondary)
                                    }
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(14)
                                .background(WordwayColors.canvasCream)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(WordwayColors.borderCrisp, lineWidth: 1)
                                )

                                if capability == PronunciationCapability.calibratedPamCloud ||
                                    capability == PronunciationCapability.calibratedPamOffline {
                                    WordwaySecondaryButton(
                                        text: isRecordingPronunciation ? "Dừng đọc" : "Đọc thử phát âm",
                                        icon: .mic,
                                        compact: true
                                    ) {
                                        handlePronunciationCapture(cardId: card.id)
                                    }
                                }

                                if let bandFb = pamBandFeedback {
                                    let isGood = bandFb.band == Band.good
                                    let isClose = bandFb.band == Band.close
                                    let bg = isGood ? WordwayColors.pamGoodSoft : (isClose ? WordwayColors.pamCloseSoft : WordwayColors.pamRetrySoft)
                                    let ink = isGood ? WordwayColors.pamGoodInk : (isClose ? WordwayColors.pamCloseInk : WordwayColors.pamRetryInk)
                                    VStack(alignment: .leading, spacing: 8) {
                                        HStack {
                                            WordwayPillTag(
                                                text: bandFb.bandLabelVi,
                                                icon: isGood || isClose ? .check : .refresh,
                                                background: bg,
                                                foreground: ink,
                                                borderColor: nil
                                            )
                                            Spacer()
                                        }
                                        if !bandFb.phonemesToPractice.isEmpty {
                                            ScrollView(.horizontal, showsIndicators: false) {
                                                HStack(spacing: 6) {
                                                    ForEach(Array(bandFb.phonemesToPractice.enumerated()), id: \.offset) { _, ph in
                                                        let chipText: String = {
                                                            if let exp = ph.expected, let heard = ph.heard {
                                                                return "/\(exp)/ → /\(heard)/"
                                                            }
                                                            if let exp = ph.expected { return "Thiếu /\(exp)/" }
                                                            if let heard = ph.heard { return "Thừa /\(heard)/" }
                                                            return "Luyện lại"
                                                        }()
                                                        WordwayPillTag(
                                                            text: chipText,
                                                            background: WordwayColors.surfaceElevated,
                                                            foreground: WordwayColors.pamRetryInk,
                                                            borderColor: WordwayColors.pamRetryInk.opacity(0.35)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    .padding(12)
                                    .background(bg.opacity(0.45))
                                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                }

                                if capability == PronunciationCapability.wordCheckOnlyOffline {
                                    if !showOfflineWordCheck {
                                        Button {
                                            showOfflineWordCheck = true
                                        } label: {
                                            HStack {
                                                HStack(spacing: 8) {
                                                    WordwayIcon(glyph: .keyboard, tint: WordwayColors.inkSecondary, size: 16)
                                                    Text("Kiểm tra gõ từ ngoại tuyến")
                                                        .font(WordwayFonts.labelChip)
                                                        .foregroundColor(WordwayColors.inkSecondary)
                                                }
                                                Spacer()
                                                WordwayIcon(glyph: .chevronDown, tint: WordwayColors.inkTertiary, size: 16)
                                            }
                                            .padding(.horizontal, 14)
                                            .padding(.vertical, 12)
                                            .background(WordwayColors.canvasCream)
                                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                            .overlay(
                                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                                    .stroke(WordwayColors.borderCrisp, lineWidth: 1)
                                            )
                                        }
                                        .buttonStyle(.plain)
                                    } else {
                                        VStack(spacing: 10) {
                                            Button {
                                                showOfflineWordCheck = false
                                            } label: {
                                                HStack {
                                                    Text("Kiểm tra gõ từ ngoại tuyến")
                                                        .font(WordwayFonts.labelChip)
                                                        .foregroundColor(WordwayColors.inkSecondary)
                                                    Spacer()
                                                    WordwayIcon(glyph: .chevronUp, tint: WordwayColors.inkTertiary, size: 16)
                                                }
                                            }
                                            .buttonStyle(.plain)
                                            WordwayTextField(
                                                label: "",
                                                placeholder: "Gõ từ bạn vừa đọc...",
                                                text: $wordCheckInput
                                            )
                                            WordwaySecondaryButton(text: "Kiểm tra từ", compact: true) {
                                                let outcome = store.core.cards.evaluateWordCheck(
                                                    cardId: card.id,
                                                    spokenTranscript: wordCheckInput
                                                )
                                                switch onEnum(of: outcome) {
                                                case .evaluated(let evaluated):
                                                    pronunciationMessage = evaluated.outcome.matched
                                                        ? "Khớp từ '\(card.term)'!"
                                                        : "Chưa khớp '\(card.term)', thử đọc lại nhé."
                                                case .failed(let failed):
                                                    pronunciationMessage = failed.messageVi
                                                }
                                            }
                                        }
                                        .padding(12)
                                        .background(WordwayColors.canvasCream)
                                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                        .overlay(
                                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                                .stroke(WordwayColors.borderCrisp, lineWidth: 1)
                                        )
                                    }
                                } else if capability == PronunciationCapability.listenAndRepeatOnly {
                                    Text("Chấm phát âm hiện hỗ trợ Tiếng Anh. Hãy nghe mẫu và nhắc lại nhé.")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }

                                if let msg = pronunciationMessage {
                                    WordwayNoticeBanner(text: msg)
                                }
                            }
                        }
                        .contentShape(Rectangle())
                        .onTapGesture {
                            if !revealed { revealed = true }
                        }
                        .padding(.horizontal, 16)
                                Spacer(minLength: 16)
                            }
                            .frame(maxWidth: .infinity, minHeight: canvasGeo.size.height)
                        }
                    }

                    // Pinned bottom decision bar
                    Group {
                        if !revealed {
                            WordwayPrimaryButton(text: "Hiện đáp án", tone: .tangerine) {
                                revealed = true
                            }
                        } else {
                            HStack(spacing: 12) {
                                WordwaySecondaryButton(
                                    text: "Chưa nhớ",
                                    icon: .refresh,
                                    lipColor: WordwayColors.dangerPrimary,
                                    borderColor: WordwayColors.dangerPrimary.opacity(0.65),
                                    inkColor: WordwayColors.dangerInk
                                ) {
                                    recordReviewOutcome(cardId: card.id, passed: false)
                                }

                                WordwayPrimaryButton(text: "Nhớ rồi", icon: .check, tone: .success) {
                                    recordReviewOutcome(cardId: card.id, passed: true)
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 10)
                    .padding(.bottom, 32)
                    .background(WordwayColors.sunlitCream)
                }
            } else {
                ScrollView {
                    VStack(spacing: 14) {
                        if reviewedInSession > 0 {
                            WordwayProgressBar(progress: 1.0, fillColor: WordwayColors.actionGreenPrimary, height: 10)
                        }
                        if store.cardsState.savedCardCount == 0 {
                            WordwayCard(
                                cornerRadius: 26,
                                padding: 24,
                                background: WordwayColors.heroPeachBg,
                                borderColor: WordwayColors.borderTonal,
                                showBottomLip: true,
                                lipColor: WordwayColors.blobPeach
                            ) {
                                VStack(spacing: 12) {
                                    WordwayMascotView(pose: .book, height: 116, animated: false, showShadow: true, showSparkles: false)
                                    Text("Chưa có thẻ để ôn tập")
                                        .font(WordwayFonts.headlineSmall)
                                        .multilineTextAlignment(.center)
                                    Text("Chụp đồ vật bằng Camera hoặc tạo thẻ mới để bắt đầu lịch ôn tập giãn cách.")
                                        .font(WordwayFonts.bodyMedium)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .multilineTextAlignment(.center)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                                        WordwaySecondaryButton(text: "Tạo thẻ", icon: .plus, compact: true, action: onOpenCreateCard)
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        } else {
                            WordwayCard(
                                cornerRadius: 26,
                                padding: 24,
                                background: WordwayColors.heroMintBg,
                                borderColor: WordwayColors.actionGreenPrimary.opacity(0.30),
                                showBottomLip: true,
                                lipColor: WordwayColors.blobSage
                            ) {
                                VStack(spacing: 12) {
                                    WordwayMascotView(pose: .celebrate, height: 122, animated: true, showShadow: true, showSparkles: false)
                                    Text("Bạn đã ôn xong thẻ hôm nay!")
                                        .font(WordwayFonts.headlineSmall)
                                        .multilineTextAlignment(.center)
                                    Text(
                                        reviewedInSession > 0
                                            ? "Bạn vừa hoàn thành \(reviewedInSession) thẻ. Hẹn gặp lại ở lượt ôn tiếp theo."
                                            : "Hiện chưa có thẻ nào đến hạn. Chụp thêm từ mới hoặc chơi trò chơi ôn từ nhé."
                                    )
                                    .font(WordwayFonts.bodyMedium)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                                        WordwaySecondaryButton(text: "Trò chơi", icon: .gamepad, compact: true, action: onOpenPlay)
                                    }
                                }
                                .frame(maxWidth: .infinity)
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 4)
                    .padding(.bottom, 88)
                }
            }
        }
        .onAppear {
            onFocusedSessionChanged(isFocusedReviewSession)
        }
        .onChange(of: isFocusedReviewSession) { _, active in
            onFocusedSessionChanged(active)
        }
        .onDisappear {
            cancelPronunciationCapture()
            onFocusedSessionChanged(false)
            if completedSummary != nil {
                completedSummary = nil
                onCelebrationChanged(false)
            }
        }
    }
}

private struct MinigameAnswerFeedback: Equatable {
    let isCorrect: Bool
    let pointsAwarded: Int
    let targetTerm: String
    let targetSense: String
}

struct ProgressPlayTabView: View {
    var store: WordwayStore
    var audioRecorder: IosAudioRecorderAdapter
    var onOpenSettings: () -> Void = {}
    var onImmersiveChanged: (Bool) -> Void = { _ in }
    @State private var activeRound: MinigameRound?
    @State private var questionIndex: Int = 0
    @State private var streakCount: Int = 0
    @State private var correctInRound: Int = 0
    @State private var answeredInRound: Int = 0
    @State private var roundStartedAt: Date = Date()
    @State private var celebrationNonce: Int = 0
    @State private var pendingFeedback: MinigameAnswerFeedback? = nil
    @State private var selectedChoiceCardId: String? = nil
    @State private var showHint: Bool = false
    @State private var revealedFlipIds: Set<String> = []
    @State private var showExitConfirm: Bool = false
    @State private var isRecordingSayWord: Bool = false
    @State private var isSayWordAsrListening: Bool = false
    @State private var sayWordAsrPartial: String = ""
    @State private var sayWordAsrRms: Float = 0
    @State private var sayWordAsrTask: Task<Void, Never>? = nil
    @State private var sayWordFeedback: String? = nil
    @State private var sayWordFeedbackIsError: Bool = false
    @State private var sayWordTimerTask: Task<Void, Never>? = nil
    @State private var completedSummary: LearningSessionSummary? = nil
    @State private var completedRoundKind: MinigameKind? = nil
    @State private var completedWasDemo: Bool = false

    private func stopActiveVoiceCapture() {
        sayWordTimerTask?.cancel()
        sayWordTimerTask = nil
        sayWordAsrTask?.cancel()
        sayWordAsrTask = nil
        store.setMicrophoneDucking(false)
        audioRecorder.cancelAndRelease()
        store.core.speechRecognizer.cancel()
        isRecordingSayWord = false
        isSayWordAsrListening = false
        sayWordAsrPartial = ""
        sayWordAsrRms = 0
    }

    private func finishMinigameRound(
        kind: MinigameKind,
        totalQuestions: Int32,
        correctCount: Int32,
        elapsedSeconds: Int32? = nil
    ) {
        stopActiveVoiceCapture()
        store.setBackgroundMusicActive(false)
        let resolvedElapsed = elapsedSeconds ?? Int32(max(1, Int(Date().timeIntervalSince(roundStartedAt))))
        completedSummary = store.core.cards.completeMinigameRound(
            gameTitleVi: cleanTitle(kind),
            totalQuestions: totalQuestions,
            correctCount: correctCount,
            elapsedSeconds: resolvedElapsed
        )
    }

    private func launchGame(kind: MinigameKind, useDemo: Bool) {
        stopActiveVoiceCapture()
        if kind == .arcadeBlitz {
            activeRound = store.startArcadeBlitzRound(maxQuestions: 16)
        } else {
            activeRound = useDemo
                ? store.core.cards.startDemoMinigameRound(kind: kind, maxQuestions: 4)
                : store.core.cards.startMinigameRound(kind: kind, maxQuestions: 5)
        }
        questionIndex = 0
        streakCount = 0
        correctInRound = 0
        answeredInRound = 0
        roundStartedAt = Date()
        showHint = false
        revealedFlipIds = []
        pendingFeedback = nil
        selectedChoiceCardId = nil
        sayWordFeedback = nil
        sayWordFeedbackIsError = false
        completedSummary = nil
        completedRoundKind = kind
        completedWasDemo = useDemo
        store.playSoundEffect(.tap)
        store.setBackgroundMusicActive(true)
        onImmersiveChanged(true)
    }

    private func startSayWordAsrCheck(_ q: MinigameQuestion) {
        let targetLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let localeId = WordwayDisplayLabels.shared.speechLocaleTag(language: targetLang)
        sayWordAsrTask?.cancel()
        isSayWordAsrListening = true
        sayWordAsrPartial = ""
        sayWordAsrRms = 0
        sayWordFeedbackIsError = false
        sayWordFeedback = "Đang nghe... hãy đọc to '\(q.targetTerm)'."

        sayWordAsrTask = Task {
            do {
                let result = try await store.core.speechRecognizer.listenOnce(
                    languageTag: localeId,
                    onPartial: { partial in
                        Task { @MainActor in
                            sayWordAsrPartial = partial
                        }
                    },
                    onRmsChanged: { rms in
                        Task { @MainActor in
                            sayWordAsrRms = rms.floatValue
                        }
                    }
                )
                guard !Task.isCancelled else { return }
                await MainActor.run {
                    isSayWordAsrListening = false
                    sayWordAsrPartial = ""
                    sayWordAsrRms = 0
                    switch onEnum(of: result) {
                    case .transcript(let transcriptObj):
                        let transcript = transcriptObj.text.trimmingCharacters(in: .whitespacesAndNewlines)
                        if transcript.isEmpty {
                            sayWordFeedbackIsError = true
                            sayWordFeedback = "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(q.targetTerm)'."
                        } else if WordCheckEvaluator.shared.evaluate(
                            expectedTerm: q.targetTerm,
                            spokenTranscript: transcript,
                            targetLanguage: targetLang
                        ).matched {
                            sayWordFeedbackIsError = false
                            sayWordFeedback = "Chuẩn rồi! Bạn vừa đọc: \"\(transcript)\""
                            submitAnswer(q, correct: true)
                        } else {
                            sayWordFeedbackIsError = true
                            sayWordFeedback = "Bạn vừa đọc: \"\(transcript)\", chưa khớp '\(q.targetTerm)'. Hãy thử đọc lại!"
                        }
                    case .unavailable:
                        let langName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: targetLang)
                        sayWordFeedbackIsError = true
                        sayWordFeedback = "Thiết bị chưa có nhận diện giọng nói ngoại tuyến cho \(langName). Hãy mở Cài đặt → Gói giọng nói ngoại tuyến hoặc bật AI đám mây."
                    case .failed(let failed):
                        let trimmedReason = failed.reason.trimmingCharacters(in: .whitespacesAndNewlines)
                        sayWordFeedbackIsError = true
                        sayWordFeedback = trimmedReason.isEmpty
                            ? "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(q.targetTerm)'."
                            : trimmedReason
                    case .cancelled:
                        break
                    }
                }
            } catch {
                await MainActor.run {
                    isSayWordAsrListening = false
                    sayWordAsrPartial = ""
                    sayWordAsrRms = 0
                    sayWordFeedbackIsError = true
                    sayWordFeedback = "Chưa nghe rõ từ bạn đọc. Hãy chạm micro và đọc rõ '\(q.targetTerm)'."
                }
            }
        }
    }

    private func triggerSayWordCapture(_ q: MinigameQuestion, isDemoRound: Bool) {
        if isSayWordAsrListening {
            store.core.speechRecognizer.stopListening()
            return
        }
        if isRecordingSayWord {
            sayWordTimerTask?.cancel()
            sayWordTimerTask = nil
            isRecordingSayWord = false
            store.setMicrophoneDucking(false)
            let rec = audioRecorder.stopRecording()
            completeSayWordAttempt(q, audioUri: rec.audioUri, isDemoRound: isDemoRound)
            return
        }
        let cap = store.cardsState.pronunciationCapability
        let pamAvailable = !isDemoRound
            && (cap == PronunciationCapability.calibratedPamCloud || cap == PronunciationCapability.calibratedPamOffline)
        if !pamAvailable {
            startSayWordAsrCheck(q)
            return
        }
        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { granted in
                Task { @MainActor in
                    if granted {
                        beginSayWordCapture(q, isDemoRound: isDemoRound)
                    } else {
                        sayWordFeedbackIsError = true
                        sayWordFeedback = "Cần quyền Micro để kiểm tra phát âm của bạn."
                    }
                }
            }
        } else {
            beginSayWordCapture(q, isDemoRound: isDemoRound)
        }
    }

    private func beginSayWordCapture(_ q: MinigameQuestion, isDemoRound: Bool) {
        store.setMicrophoneDucking(true)
        let startedLive = audioRecorder.startRecording()
        guard startedLive else {
            store.setMicrophoneDucking(false)
            startSayWordAsrCheck(q)
            return
        }
        isRecordingSayWord = true
        sayWordFeedbackIsError = false
        sayWordFeedback = "Đang ghi âm giọng đọc... chạm lại để chấm ngay."
        sayWordTimerTask?.cancel()
        sayWordTimerTask = Task {
            try? await Task.sleep(for: .milliseconds(2400))
            guard !Task.isCancelled else { return }
            if isRecordingSayWord {
                isRecordingSayWord = false
                store.setMicrophoneDucking(false)
                let rec = audioRecorder.stopRecording()
                completeSayWordAttempt(q, audioUri: rec.audioUri, isDemoRound: isDemoRound)
            }
        }
    }

    private func completeSayWordAttempt(_ q: MinigameQuestion, audioUri: String?, isDemoRound: Bool) {
        guard let uri = audioUri, !uri.isEmpty else {
            sayWordFeedbackIsError = true
            sayWordFeedback = "Chưa thu được âm thanh từ micro. Hãy nói rõ gần micro và thử lại."
            return
        }
        Task {
            guard let fb = await store.evaluateCardPronunciation(
                cardId: q.targetCardId,
                audioUri: uri
            ) else {
                sayWordFeedbackIsError = true
                sayWordFeedback = "Chưa chấm được phát âm. Hãy thử đọc lại hoặc bỏ qua."
                return
            }
            switch onEnum(of: fb) {
            case .bandEvaluated(let bandFb):
                if bandFb.band == Band.good || bandFb.band == Band.close {
                    sayWordFeedbackIsError = false
                    sayWordFeedback = "Phát âm \(bandFb.bandLabelVi)!"
                    submitAnswer(q, correct: true)
                } else {
                    sayWordFeedbackIsError = true
                    sayWordFeedback = "Kết quả: \(bandFb.bandLabelVi). Hãy nghe mẫu rồi đọc lại nhé!"
                }
            case .wrongWordSpoken(let wrong):
                sayWordFeedbackIsError = true
                sayWordFeedback = wrong.messageVi
            case .audioQualityRejected(let quality):
                sayWordFeedbackIsError = true
                sayWordFeedback = quality.messageVi
            case .offlinePamUnavailable, .languageNotCalibrated, .outOfLexicon:
                startSayWordAsrCheck(q)
            }
        }
    }

    private func cleanTitle(_ kind: MinigameKind) -> String {
        switch kind {
        case .arcadeBlitz: return "Phản xạ 60s"
        case .matchPhotoTerm: return "Ghép ảnh và từ"
        case .listenAndPick: return "Nghe và chọn ảnh"
        case .sayTheWord: return "Nói đúng từ"
        case .memoryFlip: return "Lật thẻ trí nhớ"
        case .letterScramble: return "Xếp chữ"
        case .fillInTheBlank: return "Điền vào chỗ trống"
        case .objectHunt: return "Săn đồ vật quanh bạn"
        default: return kind.titleVi
        }
    }

    private func gamePose(_ kind: MinigameKind) -> WordwayMascotPose {
        switch kind {
        case .arcadeBlitz: return .arcade
        case .listenAndPick: return .headphones
        case .sayTheWord: return .mic
        case .objectHunt: return .camera
        case .memoryFlip: return .thinking
        case .letterScramble: return .book
        case .fillInTheBlank: return .explore
        default: return .cards
        }
    }

    private func gamePalette(_ kind: MinigameKind) -> (bg: Color, border: Color, lip: Color, ink: Color, glyph: WordwayIconGlyph) {
        switch kind {
        case .matchPhotoTerm:
            return (WordwayColors.heroPeachBg, WordwayColors.borderTonal, WordwayColors.blobPeach, WordwayColors.actionOrangePrimary, .photo)
        case .listenAndPick:
            return (WordwayColors.actionGreenSoft, WordwayColors.meadowMid.opacity(0.55), WordwayColors.blobSage, WordwayColors.actionGreenPrimary, .speaker)
        case .sayTheWord:
            return (WordwayColors.accentBlueSoft, WordwayColors.accentBlueInk.opacity(0.28), Color(hex: 0xD5E5FF), WordwayColors.accentBlueInk, .mic)
        case .memoryFlip:
            return (WordwayColors.sunGoldSoft, WordwayColors.sunGold.opacity(0.55), WordwayColors.blobButter, WordwayColors.actionOrangeInk, .library)
        case .letterScramble:
            return (WordwayColors.lavenderSoft, WordwayColors.lavenderInk.opacity(0.25), Color(hex: 0xE0D7FF), WordwayColors.lavenderInk, .edit)
        case .fillInTheBlank:
            return (Color(hex: 0xF1F8E9), WordwayColors.meadowMid.opacity(0.5), WordwayColors.blobSage, WordwayColors.pamGoodInk, .dialogue)
        case .objectHunt:
            return (Color(hex: 0xFFF0E8), WordwayColors.borderTonal, WordwayColors.blobPeach, WordwayColors.actionOrangePrimary, .camera)
        default:
            return (WordwayColors.heroPeachBg, WordwayColors.borderTonal, WordwayColors.blobPeach, WordwayColors.actionOrangePrimary, .gamepad)
        }
    }

    private func speakTerm(_ term: String, slow: Bool = false) {
        store.speakTerm(term, slow: slow)
    }

    private func submitAnswer(_ q: MinigameQuestion, correct: Bool, chosenCardId: String? = nil) {
        guard pendingFeedback == nil else { return }
        stopActiveVoiceCapture()
        let outcome = store.core.cards.submitMinigameAnswer(question: q, correct: correct)
        answeredInRound += 1
        let hapticsEnabled = store.learnerState.learner.hapticsEnabled
        if correct {
            correctInRound += 1
            streakCount += 1
            celebrationNonce += 1
            store.playCorrectStreakSound(consecutiveCorrect: streakCount)
            WordwayHaptics.success(enabled: hapticsEnabled)
        } else {
            streakCount = 0
            store.playSoundEffect(.wrongSoft)
            WordwayHaptics.error(enabled: hapticsEnabled)
        }
        selectedChoiceCardId = chosenCardId
        withAnimation(.spring(response: 0.28, dampingFraction: 0.82)) {
            pendingFeedback = MinigameAnswerFeedback(
                isCorrect: correct,
                pointsAwarded: Int(outcome.pointsAwarded),
                targetTerm: q.targetTerm,
                targetSense: q.targetSense
            )
        }
    }

    private func advanceAfterFeedback(in round: MinigameRound) {
        store.playSoundEffect(.tap)
        withAnimation(.easeOut(duration: 0.18)) {
            pendingFeedback = nil
            selectedChoiceCardId = nil
        }
        showHint = false
        revealedFlipIds = []
        sayWordFeedback = nil
        sayWordFeedbackIsError = false
        questionIndex += 1
        if questionIndex >= round.questions.count {
            finishMinigameRound(
                kind: round.kind,
                totalQuestions: Int32(round.questions.count),
                correctCount: Int32(correctInRound)
            )
        }
    }

    private func skipCurrentQuestion(in round: MinigameRound) {
        guard pendingFeedback == nil else { return }
        stopActiveVoiceCapture()
        pendingFeedback = nil
        selectedChoiceCardId = nil
        sayWordFeedback = nil
        sayWordFeedbackIsError = false
        streakCount = 0
        showHint = false
        revealedFlipIds = []
        questionIndex += 1
        if questionIndex >= round.questions.count {
            finishMinigameRound(
                kind: round.kind,
                totalQuestions: Int32(round.questions.count),
                correctCount: Int32(correctInRound)
            )
        }
    }

    var body: some View {
        let _ = store.cardsState.revision
        let _ = store.modelPacksState.packs
        let activeTargetLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
        let activeTargetLangName = WordwayDisplayLabels.shared.targetLanguageNameVi(language: activeTargetLang)
        let activeLanguageCode = LanguageCode.companion.fromIsoCode(isoCode: activeTargetLang.isoCode)
        let asrLocale = WordwayDisplayLabels.shared.speechLocaleTag(language: activeTargetLang)
        let isTargetAsrReady = store.core.speechRecognizer.isAvailable(language: activeLanguageCode)
        let isOfflineProcessing = store.learnerState.processingMode == ProcessingMode.offline
        let availability = store.core.cards.minigameAvailability(
            osOfflineAsrAvailable: isTargetAsrReady,
            remainingCloudAsks: nil,
            includeObjectHunt: false
        )
        let dailyPoints = Int(store.core.cards.minigameDailyPoints())

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()

            if let summary = completedSummary {
                WordwayCompletionCelebrationView(
                    store: store,
                    summary: summary,
                    primaryButtonTitle: "Tiếp tục",
                    secondaryButtonTitle: completedRoundKind.map { "Chơi lại \(cleanTitle($0))" },
                    onSecondaryAction: completedRoundKind.map { kind in
                        { launchGame(kind: kind, useDemo: completedWasDemo) }
                    },
                    onContinue: {
                        store.setBackgroundMusicActive(false)
                        completedSummary = nil
                        activeRound = nil
                        streakCount = 0
                        showHint = false
                        onImmersiveChanged(false)
                    }
                )
            } else {
                if activeRound != nil {
                    WordwaySceneryBackdrop(
                        showMeadowHills: true,
                        showCornerBlobs: false,
                        showSparkles: false
                    )
                }

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if let round = activeRound {
                            if round.kind == .arcadeBlitz {
                                ArcadeBlitzPlayView(
                                    store: store,
                                    initialRound: round,
                                    initialBestScore: Int(store.learnerState.activeTrack?.arcadeBestScore ?? 0),
                                    onLoadNextBatch: { store.startArcadeBlitzRound(maxQuestions: 16) },
                                    onSpeakTerm: { term in speakTerm(term, slow: false) },
                                    onSubmitAnswer: { q, correct in
                                        _ = store.core.cards.submitMinigameAnswer(question: q, correct: correct)
                                    },
                                    onStepArcade: { state, cardId, correct in
                                        store.core.cards.stepArcadeBlitz(state: state, cardId: cardId, correct: correct)
                                    },
                                    onRecordFinalScore: { finalScore in
                                        store.recordArcadeBlitzScore(finalScore)
                                    },
                                    onCelebration: { celebrationNonce += 1 },
                                    onArcadeFinished: { totalAnswered, correctCount, elapsedSeconds in
                                        finishMinigameRound(
                                            kind: .arcadeBlitz,
                                            totalQuestions: totalAnswered,
                                            correctCount: correctCount,
                                            elapsedSeconds: elapsedSeconds
                                        )
                                    },
                                    onRequestExit: { isFinished in
                                        if isFinished {
                                            store.setBackgroundMusicActive(false)
                                            completedSummary = nil
                                            activeRound = nil
                                            onImmersiveChanged(false)
                                        } else {
                                            showExitConfirm = true
                                        }
                                    }
                                )
                            } else {
                            HStack(spacing: 12) {
                                WordwayIconButton(
                                    glyph: .back,
                                    size: 44,
                                    cornerRadius: 22,
                                    faceColor: WordwayColors.surfaceTonal,
                                    borderColor: WordwayColors.borderTonal,
                                    lipColor: WordwayColors.blobPeach,
                                    accessibilityLabelText: "Thoát"
                                ) {
                                    stopActiveVoiceCapture()
                                    if questionIndex >= round.questions.count {
                                        store.setBackgroundMusicActive(false)
                                        activeRound = nil
                                        onImmersiveChanged(false)
                                    } else {
                                        showExitConfirm = true
                                    }
                                }
                                VStack(spacing: 5) {
                                    Text(questionIndex < round.questions.count
                                        ? "\(questionIndex + 1) / \(round.questions.count)"
                                        : "Hoàn thành!")
                                        .font(WordwayFonts.titleSmall)
                                        .monospacedDigit()
                                        .foregroundColor(WordwayColors.inkWarmBrown)
                                    WordwayProgressBar(
                                        progress: Double(questionIndex) / Double(max(1, round.questions.count)),
                                        fillColor: round.kind == .listenAndPick
                                            ? WordwayColors.actionGreenPrimary
                                            : WordwayColors.brandTangerine,
                                        height: 12
                                    )
                                }
                                WordwayPillTag(
                                    text: round.isDemoRound ? "Khởi động" : "\(dailyPoints)",
                                    icon: .star,
                                    background: WordwayColors.sunGoldSoft,
                                    foreground: WordwayColors.inkWarmBrown,
                                    borderColor: WordwayColors.sunGold
                                )
                            }

                            if questionIndex < round.questions.count {
                                let q = round.questions[questionIndex]
                                let isQuestionLocked = pendingFeedback != nil

                                if q.kind == MinigameKind.listenAndPick {
                                    VStack(spacing: 14) {
                                        HStack(spacing: 12) {
                                            Spacer().frame(width: 54)
                                            WordwayPulsingOrb(glyph: .speaker, orbSize: 86) {
                                                speakTerm(q.targetTerm, slow: false)
                                            }
                                            WordwayTurtleSlowButton(
                                                isActive: store.isTermSpeaking(q.targetTerm, slow: true)
                                            ) {
                                                speakTerm(q.targetTerm, slow: true)
                                            }
                                        }
                                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                                            ForEach(q.choices, id: \.cardId) { choice in
                                                let isPicked = selectedChoiceCardId == choice.cardId
                                                let isTarget = choice.cardId == q.targetCardId
                                                let tileColors = minigameTileColors(
                                                    isTarget: isTarget,
                                                    isPicked: isPicked,
                                                    feedback: pendingFeedback
                                                )
                                                Button {
                                                    submitAnswer(q, correct: isTarget, chosenCardId: choice.cardId)
                                                } label: {
                                                    VStack(spacing: 6) {
                                                        WordwayPhotoVisual(photoUri: choice.photoUri, label: choice.sense, height: 84, cornerRadius: 12)
                                                        Text(choice.sense).font(WordwayFonts.titleSmall).foregroundColor(WordwayColors.inkPrimary)
                                                    }
                                                    .padding(12)
                                                    .background(tileColors.background)
                                                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                                    .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(tileColors.border, lineWidth: (isPicked || (pendingFeedback != nil && isTarget)) ? 2.5 : 1.5))
                                                    .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(WordwayColors.blobPeach).offset(y: 4))
                                                    .padding(.bottom, 4)
                                                }
                                                .buttonStyle(.plain)
                                                .disabled(isQuestionLocked)
                                            }
                                        }
                                    }
                                } else if q.kind == MinigameKind.sayTheWord {
                                    VStack(spacing: 16) {
                                        WordwayCard(cornerRadius: 26, padding: 18, background: WordwayColors.heroPeachBg, borderColor: WordwayColors.borderTonal, showBottomLip: true, lipColor: WordwayColors.blobPeach) {
                                            WordwayPhotoVisual(photoUri: q.photoUri, label: q.targetSense, height: 132, cornerRadius: 18)
                                            VStack(spacing: 4) {
                                                Text(q.targetTerm).font(WordwayFonts.headlineLarge).foregroundColor(WordwayColors.actionOrangePrimary)
                                                Text(q.targetSense).font(WordwayFonts.titleSmall).foregroundColor(WordwayColors.inkWarmBrown)
                                            }
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 14)
                                            .background(WordwayColors.sunGoldSoft)
                                            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                                        }
                                        HStack(spacing: 8) {
                                            WordwayPillTag(text: "Tốt", background: WordwayColors.pamGoodSoft, foreground: WordwayColors.pamGoodInk, borderColor: nil)
                                            WordwayPillTag(text: "Gần đúng", background: WordwayColors.pamCloseSoft, foreground: WordwayColors.pamCloseInk, borderColor: nil)
                                            WordwayPillTag(text: "Cần luyện", background: WordwayColors.pamRetrySoft, foreground: WordwayColors.pamRetryInk, borderColor: nil)
                                        }
                                        if isRecordingSayWord || isSayWordAsrListening {
                                            let liveText = sayWordAsrPartial.isEmpty
                                                ? "Đang lắng nghe giọng đọc của bạn..."
                                                : sayWordAsrPartial
                                            WordwayPillTag(
                                                text: liveText,
                                                icon: .mic,
                                                background: WordwayColors.heroPeachBg,
                                                foreground: WordwayColors.actionOrangePrimary,
                                                borderColor: WordwayColors.brandTangerine
                                            )
                                        }
                                        if let fb = sayWordFeedback, pendingFeedback == nil {
                                            WordwayNoticeBanner(text: fb, isError: sayWordFeedbackIsError)
                                        }
                                        if isOfflineProcessing && !isTargetAsrReady && pendingFeedback == nil {
                                            WordwayNoticeBanner(
                                                text: "Chưa có nhận giọng nói ngoại tuyến cho \(activeTargetLangName). Tải gói Whisper hoặc bật nhận giọng nói trên máy trong Cài đặt.",
                                                actionLabel: "Gói giọng nói ngoại tuyến"
                                            ) {
                                                stopActiveVoiceCapture()
                                                store.setBackgroundMusicActive(false)
                                                activeRound = nil
                                                onImmersiveChanged(false)
                                                onOpenSettings()
                                            }
                                        }
                                        let liveMicLevel = isSayWordAsrListening ? sayWordAsrRms : audioRecorder.normalizedLevel
                                        HStack(spacing: 18) {
                                            WordwayTurtleSlowButton(
                                                compact: true,
                                                isActive: store.isTermSpeaking(q.targetTerm, slow: true)
                                            ) {
                                                speakTerm(q.targetTerm, slow: true)
                                            }
                                            WordwayPulsingOrb(glyph: .mic, orbSize: 86, isPulsing: !isQuestionLocked) {
                                                guard !isQuestionLocked else { return }
                                                triggerSayWordCapture(q, isDemoRound: round.isDemoRound)
                                            }
                                            .scaleEffect((isRecordingSayWord || isSayWordAsrListening) ? (1.0 + CGFloat(liveMicLevel) * 0.14) : 1.0)
                                            .disabled(isQuestionLocked)
                                            WordwayTonalChip(text: "Bỏ qua", unselectedBg: WordwayColors.sunGoldSoft) {
                                                skipCurrentQuestion(in: round)
                                            }
                                            .disabled(isQuestionLocked)
                                        }
                                        if sayWordFeedbackIsError && !isQuestionLocked {
                                            WordwayGhostButton(text: "Đánh dấu cần ôn thêm & sang từ tiếp") {
                                                submitAnswer(q, correct: false)
                                            }
                                        }
                                    }
                                } else if q.kind == MinigameKind.matchPhotoTerm || q.kind == MinigameKind.memoryFlip {
                                    let isFlip = q.kind == MinigameKind.memoryFlip
                                    HStack {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(q.promptText).font(WordwayFonts.titleMedium)
                                            if showHint {
                                                Text("Gợi ý: '\(q.targetSense)'")
                                                    .font(WordwayFonts.labelChip)
                                                    .foregroundColor(WordwayColors.actionGreenPrimary)
                                            }
                                        }
                                        Spacer()
                                        WordwayIconButton(
                                            glyph: .speaker,
                                            size: 44,
                                            cornerRadius: 14,
                                            faceColor: WordwayColors.surfaceTonal,
                                            borderColor: WordwayColors.borderTonal,
                                            tint: WordwayColors.actionOrangePrimary,
                                            isActive: store.isTermSpeaking(q.targetTerm, slow: false),
                                            accessibilityLabelText: "Nghe từ"
                                        ) {
                                            speakTerm(q.targetTerm, slow: false)
                                        }
                                    }
                                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                                        ForEach(Array(q.choices.enumerated()), id: \.element.cardId) { idx, choice in
                                            let isUp = !isFlip || revealedFlipIds.contains(choice.cardId) || showHint || isQuestionLocked
                                            if !isUp {
                                                WordwayOrangeCardBack(winkingVariant: idx) {
                                                    revealedFlipIds.insert(choice.cardId)
                                                }
                                                .frame(height: 148)
                                            } else {
                                                let isPicked = selectedChoiceCardId == choice.cardId
                                                let isTarget = choice.cardId == q.targetCardId
                                                let tileColors = minigameTileColors(
                                                    isTarget: isTarget,
                                                    isPicked: isPicked,
                                                    feedback: pendingFeedback
                                                )
                                                Button {
                                                    submitAnswer(q, correct: isTarget, chosenCardId: choice.cardId)
                                                } label: {
                                                    VStack(spacing: 6) {
                                                        WordwayPhotoVisual(photoUri: choice.photoUri, label: choice.sense, height: 80, cornerRadius: 12)
                                                        Text(choice.sense)
                                                            .font(WordwayFonts.titleSmall)
                                                            .foregroundColor(WordwayColors.inkPrimary)
                                                            .lineLimit(2)
                                                            .multilineTextAlignment(.center)
                                                    }
                                                    .padding(10)
                                                    .frame(maxWidth: .infinity)
                                                    .frame(height: 144)
                                                    .background(tileColors.background)
                                                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                                                    .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(tileColors.border, lineWidth: (isPicked || (pendingFeedback != nil && isTarget)) ? 2.5 : 2))
                                                    .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(WordwayColors.blobPeach).offset(y: 4))
                                                    .padding(.bottom, 4)
                                                }
                                                .buttonStyle(.plain)
                                                .disabled(isQuestionLocked)
                                            }
                                        }
                                    }
                                    HStack(spacing: 10) {
                                        Text(streakCount >= 2 ? "Chuỗi \(streakCount) câu đúng" : "Chạm thẻ để ghép cặp đúng")
                                            .font(WordwayFonts.titleSmall)
                                            .monospacedDigit()
                                            .foregroundColor(streakCount >= 2 ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 12)
                                            .background(WordwayColors.heroPeachBg)
                                            .clipShape(Capsule())
                                            .overlay(Capsule().stroke(WordwayColors.borderTonal, lineWidth: 1.5))
                                        WordwayIconButton(
                                            glyph: .hint,
                                            size: 48,
                                            cornerRadius: 24,
                                            faceColor: showHint ? WordwayColors.sunGold : WordwayColors.sunGoldSoft,
                                            borderColor: WordwayColors.sunGold,
                                            lipColor: WordwayColors.brandTangerine,
                                            tint: WordwayColors.inkWarmBrown,
                                            accessibilityLabelText: "Gợi ý"
                                        ) {
                                            if !isQuestionLocked { showHint.toggle() }
                                        }
                                    }
                                } else if q.kind == MinigameKind.letterScramble {
                                    LetterScrambleArenaView(
                                        question: q,
                                        isLocked: isQuestionLocked,
                                        isSpeaking: store.isTermSpeaking(q.targetTerm, slow: false),
                                        onSpeak: { speakTerm(q.targetTerm, slow: false) },
                                        onPrefixHint: { tiles, targetTerm, selected in
                                            store.core.cards.letterScramblePrefixHint(
                                                tiles: tiles,
                                                targetTerm: targetTerm,
                                                selectedIndices: selected.map { KotlinInt(value: Int32($0)) }
                                            ).map { Int($0.int32Value) }
                                        },
                                        onEvaluate: { tiles, targetTerm, selected in
                                            store.core.cards.evaluateLetterScramble(
                                                tiles: tiles,
                                                targetTerm: targetTerm,
                                                selectedIndices: selected.map { KotlinInt(value: Int32($0)) }
                                            )
                                        },
                                        onAnswer: { correct in submitAnswer(q, correct: correct) },
                                        onSkip: {
                                            skipCurrentQuestion(in: round)
                                        }
                                    )
                                } else {
                                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                                        Text(q.promptText).font(WordwayFonts.titleMedium)
                                        if let sentence = q.blankSentence, !sentence.isEmpty {
                                            Text(sentence)
                                                .font(WordwayFonts.bodyLarge)
                                                .frame(maxWidth: .infinity, alignment: .leading)
                                                .padding(14)
                                                .background(WordwayColors.heroPeachBg)
                                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                                .overlay(
                                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                                        .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                                                )
                                        }
                                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                                            ForEach(q.choices, id: \.cardId) { choice in
                                                WordwaySecondaryButton(
                                                    text: choice.term,
                                                    compact: true,
                                                    enabled: !isQuestionLocked
                                                ) {
                                                    submitAnswer(q, correct: choice.cardId == q.targetCardId, chosenCardId: choice.cardId)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        ArcadeBlitzHeroCard(
                            bestScore: Int(store.learnerState.activeTrack?.arcadeBestScore ?? 0),
                            savedCardCount: Int(store.cardsState.savedCardCount)
                        ) {
                            launchGame(kind: .arcadeBlitz, useDemo: false)
                        }

                        let classicGames = availability.filter { $0.kind != .arcadeBlitz }
                        Text("Trò chơi ôn từ (\(classicGames.count))")
                            .font(WordwayFonts.titleMedium)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkPrimary)

                        ForEach(classicGames, id: \.kind) { entry in
                            let pal = gamePalette(entry.kind)
                            WordwayCard(cornerRadius: 22, padding: 16, background: pal.bg, borderColor: pal.border, showBottomLip: true, lipColor: pal.lip) {
                                HStack(spacing: 12) {
                                    ZStack {
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .fill(WordwayColors.surfaceElevated)
                                            .frame(width: 54, height: 54)
                                            .overlay(
                                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                                    .stroke(pal.ink.opacity(0.25), lineWidth: 1.5)
                                            )
                                        WordwayIcon(glyph: pal.glyph, tint: pal.ink, size: 26, strokeWidth: 2.4)
                                    }
                                    VStack(alignment: .leading, spacing: 3) {
                                        Text(cleanTitle(entry.kind)).font(WordwayFonts.titleMedium)
                                        if let reason = entry.lockMessageVi, !entry.isAvailable {
                                            Text(reason)
                                                .font(WordwayFonts.bodySmall)
                                                .foregroundColor(WordwayColors.actionOrangeInk)
                                        }
                                    }
                                    Spacer()
                                    WordwayMascotView(pose: gamePose(entry.kind), height: 54, animated: false, showShadow: false)
                                }
                                if entry.isAvailable {
                                    if entry.kind == .sayTheWord && isOfflineProcessing && !isTargetAsrReady {
                                        Text("Chưa có nhận giọng nói ngoại tuyến cho \(activeTargetLangName) — mở Cài đặt → Gói giọng nói ngoại tuyến để tải Whisper hoặc bật nhận giọng nói trên máy.")
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.actionOrangeInk)
                                        WordwayGhostButton(text: "Gói giọng nói ngoại tuyến", icon: .settings, action: onOpenSettings)
                                    }
                                    WordwayPrimaryButton(text: "Chơi ngay", icon: .gamepad, tone: .tangerine, compact: true) {
                                        launchGame(kind: entry.kind, useDemo: false)
                                    }
                                } else if entry.lockReason == .offlineAsrUnavailable {
                                    WordwaySecondaryButton(
                                        text: "Mở Gói giọng nói ngoại tuyến",
                                        icon: .settings,
                                        compact: true,
                                        action: onOpenSettings
                                    )
                                } else if entry.canTryWithDemoCards {
                                    WordwayPrimaryButton(text: "Chơi bằng bộ từ khởi động", icon: .gamepad, tone: .tangerine, compact: true) {
                                        launchGame(kind: entry.kind, useDemo: true)
                                    }
                                }
                            }
                        }
                    }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, activeRound != nil ? 16 : 4)
                    .padding(.bottom, pendingFeedback != nil ? 210 : (activeRound != nil ? 44 : 92))
                }

                // Duolingo-style sticky bottom feedback tray for standard Minigames (excludes Arcade Blitz)
                if let round = activeRound,
                   round.kind != .arcadeBlitz,
                   let feedback = pendingFeedback {
                    VStack(spacing: 0) {
                        Spacer()
                        minigameFeedbackTray(feedback: feedback) {
                            advanceAfterFeedback(in: round)
                        }
                    }
                    .transition(.move(edge: .bottom).combined(with: .opacity))
                }

                WordwayCelebrationBurst(triggerKey: celebrationNonce)
            }

            if showExitConfirm, activeRound != nil, completedSummary == nil {
                WordwayDialogOverlay(
                    title: "Thoát ván chơi?",
                    message: "Các câu bạn đã trả lời vẫn được lưu vào lịch ôn tập.",
                    confirmText: "Thoát ván",
                    confirmTone: .burntOrange,
                    dismissText: "Chơi tiếp",
                    badgePose: .waveBye,
                    headerTint: WordwayColors.heroPeachBg,
                    onConfirm: {
                        stopActiveVoiceCapture()
                        store.setBackgroundMusicActive(false)
                        showExitConfirm = false
                        completedSummary = nil
                        pendingFeedback = nil
                        selectedChoiceCardId = nil
                        activeRound = nil
                        streakCount = 0
                        showHint = false
                        onImmersiveChanged(false)
                    },
                    onDismiss: { showExitConfirm = false }
                )
            }
        }
        .onAppear {
            store.speechRecognizer.refreshAvailability(localeIdentifier: asrLocale)
        }
        .onDisappear {
            stopActiveVoiceCapture()
            store.setBackgroundMusicActive(false)
            onImmersiveChanged(false)
        }
    }

    private func minigameTileColors(
        isTarget: Bool,
        isPicked: Bool,
        feedback: MinigameAnswerFeedback?
    ) -> (border: Color, background: Color) {
        guard let feedback else {
            return (WordwayColors.borderTonal, WordwayColors.surfaceElevated)
        }
        if isTarget {
            return (WordwayColors.actionGreenPrimary, WordwayColors.actionGreenSoft)
        }
        if isPicked && !feedback.isCorrect {
            return (WordwayColors.dangerPrimary, WordwayColors.dangerSoft)
        }
        return (WordwayColors.borderCrisp, WordwayColors.surfaceElevated)
    }

    @ViewBuilder
    private func minigameFeedbackTray(
        feedback: MinigameAnswerFeedback,
        onContinue: @escaping () -> Void
    ) -> some View {
        let trayBg = feedback.isCorrect ? WordwayColors.actionGreenSoft : WordwayColors.dangerSoft
        let borderTop = feedback.isCorrect
            ? WordwayColors.actionGreenPrimary.opacity(0.35)
            : WordwayColors.dangerPrimary.opacity(0.35)
        let titleInk = feedback.isCorrect ? WordwayColors.pamGoodInk : WordwayColors.dangerInk

        VStack(alignment: .leading, spacing: 12) {
            Rectangle()
                .fill(borderTop)
                .frame(height: 2)

            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 10) {
                    ZStack {
                        Circle()
                            .fill(feedback.isCorrect ? WordwayColors.actionGreenPrimary : WordwayColors.dangerPrimary)
                            .frame(width: 28, height: 28)
                        WordwayIcon(
                            glyph: feedback.isCorrect ? .check : .close,
                            tint: WordwayColors.inkOnDark,
                            size: 14,
                            strokeWidth: 2.6
                        )
                    }
                    Text(feedback.isCorrect ? "Đúng rồi!" : "Chưa chính xác")
                        .font(WordwayFonts.headlineSmall)
                        .foregroundColor(titleInk)
                    Spacer()
                    if feedback.isCorrect && feedback.pointsAwarded > 0 {
                        WordwayPillTag(
                            text: "+\(feedback.pointsAwarded) XP",
                            background: WordwayColors.surfaceElevated,
                            foreground: WordwayColors.pamGoodInk,
                            borderColor: WordwayColors.actionGreenPrimary.opacity(0.35)
                        )
                    }
                }

                if feedback.isCorrect {
                    Text("\(feedback.targetTerm) · \(feedback.targetSense)")
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.pamGoodInk)
                } else {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Đáp án đúng: \(feedback.targetTerm)")
                            .font(WordwayFonts.titleMedium)
                            .foregroundColor(WordwayColors.dangerInk)
                        if !feedback.targetSense.isEmpty {
                            Text(feedback.targetSense)
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                    }
                }

                WordwayPrimaryButton(
                    text: "Tiếp tục",
                    icon: .forward,
                    tone: feedback.isCorrect ? .success : .danger,
                    action: onContinue
                )
            }
            .padding(.horizontal, 18)
            .padding(.top, 2)
            .padding(.bottom, 16)
        }
        .frame(maxWidth: .infinity)
        .background(trayBg.ignoresSafeArea(edges: .bottom))
    }
}

struct LetterScrambleArenaView: View {
    let question: MinigameQuestion
    var isLocked: Bool = false
    var isSpeaking: Bool = false
    let onSpeak: () -> Void
    let onPrefixHint: ([String], String, [Int]) -> [Int]
    let onEvaluate: ([String], String, [Int]) -> LetterScrambleEvaluation
    let onAnswer: (Bool) -> Void
    let onSkip: () -> Void

    @State private var selectedIndices: [Int] = []

    private var letters: [String] {
        MinigameRules.shared.letterScrambleTiles(question: question)
    }

    private var evaluation: LetterScrambleEvaluation {
        onEvaluate(letters, question.targetTerm, selectedIndices)
    }

    private var slotCount: Int {
        evaluation.expectedAnswer.count
    }

    var body: some View {
        let currentEval = evaluation
        WordwayCard(
            cornerRadius: 24,
            padding: 18,
            background: WordwayColors.surfaceElevated,
            borderColor: WordwayColors.borderTonal,
            showBottomLip: true,
            lipColor: WordwayColors.blobPeach
        ) {
            VStack(spacing: 14) {
                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Xếp chữ cho nghĩa")
                            .font(WordwayFonts.labelChip)
                            .foregroundColor(WordwayColors.inkSecondary)
                        Text(question.targetSense)
                            .font(WordwayFonts.headlineSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                    }
                    Spacer()
                    WordwayIconButton(
                        glyph: .speaker,
                        size: 44,
                        cornerRadius: 22,
                        faceColor: WordwayColors.heroPeachBg,
                        borderColor: WordwayColors.borderTonal,
                        lipColor: WordwayColors.blobPeach,
                        tint: WordwayColors.actionOrangePrimary,
                        isActive: isSpeaking,
                        accessibilityLabelText: "Nghe gợi ý phát âm",
                        action: onSpeak
                    )
                }

                if let uri = question.photoUri {
                    WordwayPhotoVisual(photoUri: uri, label: question.targetSense, height: 110, cornerRadius: 16)
                }

                LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 8)], spacing: 8) {
                    ForEach(0..<slotCount, id: \.self) { slotIndex in
                        let pickedIdx = slotIndex < selectedIndices.count ? selectedIndices[slotIndex] : nil
                        let charText = pickedIdx.flatMap { idx in
                            idx < letters.count ? letters[idx].uppercased() : nil
                        } ?? ""
                        let filled = pickedIdx != nil
                        Button {
                            if filled {
                                selectedIndices.remove(at: slotIndex)
                            }
                        } label: {
                            Text(charText)
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(WordwayColors.actionOrangeInk)
                                .frame(width: 44, height: 46)
                                .background(filled ? WordwayColors.heroPeachBg : WordwayColors.canvasCream)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(
                                            filled ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                            lineWidth: filled ? 2 : 1.5
                                        )
                                )
                        }
                        .buttonStyle(.plain)
                        .disabled(!filled || isLocked)
                    }
                }

                LazyVGrid(columns: [GridItem(.adaptive(minimum: 44), spacing: 8)], spacing: 8) {
                    ForEach(Array(letters.enumerated()), id: \.offset) { tileIdx, letter in
                        let used = selectedIndices.contains(tileIdx)
                        Button {
                            if !used && selectedIndices.count < slotCount {
                                selectedIndices.append(tileIdx)
                            }
                        } label: {
                            Text(letter.uppercased())
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                                .frame(width: 44, height: 46)
                                .background(WordwayColors.brandTangerine)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(WordwayColors.brandTangerineBorder, lineWidth: 1.5)
                                )
                                .opacity(used ? 0.25 : 1.0)
                        }
                        .buttonStyle(.plain)
                        .disabled(used || selectedIndices.count >= slotCount || isLocked)
                    }
                }

                HStack(spacing: 8) {
                    WordwayTonalChip(text: "Gợi ý 1 chữ", icon: .hint, unselectedBg: WordwayColors.sunGoldSoft) {
                        if !isLocked {
                            selectedIndices = onPrefixHint(letters, question.targetTerm, selectedIndices)
                        }
                    }
                    WordwayTonalChip(text: "Xóa 1") {
                        if !isLocked && !selectedIndices.isEmpty {
                            selectedIndices.removeLast()
                        }
                    }
                    WordwayTonalChip(text: "Xếp lại") {
                        if !isLocked {
                            selectedIndices = []
                        }
                    }
                }

                HStack(spacing: 10) {
                    WordwayPrimaryButton(
                        text: "Kiểm tra",
                        icon: .check,
                        tone: .success,
                        compact: true,
                        enabled: currentEval.isComplete && !isLocked
                    ) {
                        onAnswer(currentEval.isCorrect)
                    }
                    WordwaySecondaryButton(text: "Bỏ qua", compact: true, enabled: !isLocked, action: onSkip)
                }
            }
        }
        .onChange(of: question.targetCardId) { _, _ in
            selectedIndices = []
        }
    }
}

struct PacksSettingsTabView: View {
    var store: WordwayStore
    var enableMoments: Bool = false
    var onOpenMoments: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @Environment(\.openURL) private var openURL
    @State private var showCloudConsentDialog: Bool = false
    @State private var showOssLicensesSheet: Bool = false
    @State private var showDiagnostics: Bool = false

    private var supportedLanguages: [TargetLanguageCode] {
        WordwayDisplayLabels.shared.supportedV1TargetLanguages
    }
    private let supportedLevels: [Level] = [.a1, .a2, .b1, .b2, .c1]
    private let supportedPersonas: [Persona] = [.buddy, .coach, .traveler]
    private let dailyGoalOptions: [Int] = IosOnboardingDraft.validDailyGoalMinutes
    private let ttsRateOptions: [(label: String, rate: Float)] = [
        ("0.75×", 0.75),
        ("1.0×", 1.0),
        ("1.25×", 1.25),
    ]

    private var ossNoticeText: String {
        if let url = Bundle.main.url(forResource: "THIRD_PARTY_NOTICE", withExtension: "txt"),
           let text = try? String(contentsOf: url, encoding: .utf8) {
            return text
        }
        return "Wordway sử dụng Gemma 4 (Apache 2.0), Google AI Edge LiteRT-LM (Apache 2.0), Kotlin Multiplatform, SQLDelight, SKIE, Nunito & Be Vietnam Pro (SIL OFL 1.1)."
    }

    private var selectedTtsRateIndex: Int {
        let rate = store.learnerState.learner.ttsSpeechRate
        if rate < 0.88 { return 0 }
        if rate > 1.12 { return 2 }
        return 1
    }

    private var cameraPermissionStatusVi: (label: String, granted: Bool) {
        switch store.cameraController.availability {
        case .liveReady:
            return ("Đã cấp quyền", true)
        case .permissionRequired:
            return ("Chưa cấp quyền", false)
        case .permissionDenied:
            return ("Đã từ chối", false)
        case .unavailable:
            return ("Không khả dụng", false)
        }
    }

    private var micPermissionStatusVi: (label: String, granted: Bool) {
        let micGranted = store.audioRecorder.availability == .ready
        let speechState = store.speechRecognizer.authorizationState
        if micGranted && (speechState == .authorized || speechState == .unavailable) {
            return ("Đã cấp quyền", true)
        }
        if store.audioRecorder.availability == .denied || speechState == .denied {
            return ("Đã từ chối", false)
        }
        if store.audioRecorder.availability == .unavailable && speechState == .unavailable {
            return ("Không khả dụng", false)
        }
        return ("Chưa cấp quyền", false)
    }

    private func openSystemAppSettings() {
        #if canImport(UIKit)
        if let settingsUrl = URL(string: UIApplication.openSettingsURLString) {
            openURL(settingsUrl)
        }
        #endif
    }

    var body: some View {
        let learner = store.learnerState.learner

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        Text("Cài đặt")
                            .font(WordwayFonts.headlineLarge)
                            .foregroundColor(WordwayColors.inkPrimary)
                        Spacer()
                    }

                    if let statusNotice = store.statusNotice, !statusNotice.isEmpty {
                        WordwayNoticeBanner(text: statusNotice, actionLabel: "Đóng") {
                            store.statusNotice = nil
                        }
                    }

                    // MARK: Group 1 — Học tập
                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                        HStack {
                            Text("Học tập").font(WordwayFonts.titleLarge)
                            Spacer()
                            WordwayPillTag(
                                text: "Ngôn ngữ gốc: Tiếng Việt",
                                background: WordwayColors.actionGreenSoft,
                                foreground: WordwayColors.pamGoodInk,
                                borderColor: nil
                            )
                        }

                        Text("Ngôn ngữ đang học")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        LazyVGrid(
                            columns: [GridItem(.adaptive(minimum: 112), spacing: 8)],
                            alignment: .leading,
                            spacing: 8
                        ) {
                            ForEach(supportedLanguages, id: \.isoCode) { lang in
                                let isActive = store.learnerState.activeTrack?.targetLanguage == lang
                                WordwayTonalChip(
                                    text: WordwayDisplayLabels.shared.targetLanguageNameVi(language: lang),
                                    selected: isActive
                                ) {
                                    store.playSoundEffect(.tap)
                                    if let existing = store.learnerState.tracks.first(where: { $0.targetLanguage == lang }) {
                                        switch onEnum(of: store.core.learner.switchActiveTrack(trackId: existing.id)) {
                                        case .succeeded:
                                            break
                                        case .failed(let failed):
                                            store.lastErrorMessage = failed.messageVi
                                        }
                                    } else {
                                        let currentLevel = store.learnerState.activeTrack?.level ?? Level.a2
                                        let outcome = store.core.learner.createTrack(
                                            targetLanguage: lang,
                                            level: currentLevel,
                                            dailyReviewCap: WordwayCore.companion.DEFAULT_DAILY_REVIEW_CAP,
                                            activate: true
                                        )
                                        switch onEnum(of: outcome) {
                                        case .succeeded:
                                            break
                                        case .failed(let failed):
                                            store.lastErrorMessage = failed.messageVi
                                        }
                                    }
                                }
                            }
                        }

                        WordwayDivider()

                        let activeLang = store.learnerState.activeTrack?.targetLanguage ?? TargetLanguageCode.en
                        let scaleName = WordwayDisplayLabels.shared.levelScaleName(targetLanguage: activeLang)
                        Text("Trình độ (\(scaleName))")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        WordwayWrapLayout(horizontalSpacing: 8, verticalSpacing: 8) {
                            ForEach(supportedLevels, id: \.name) { lvl in
                                let isSelected = store.learnerState.activeTrack?.level == lvl
                                let levelLabel = WordwayDisplayLabels.shared.levelCode(
                                    targetLanguage: activeLang,
                                    level: lvl
                                )
                                WordwayTonalChip(text: levelLabel, selected: isSelected) {
                                    store.playSoundEffect(.tap)
                                    store.updateTrackLevel(lvl)
                                }
                            }
                        }

                        WordwayDivider()

                        Text("Phong cách gia sư")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        VStack(spacing: 8) {
                            ForEach(supportedPersonas, id: \.name) { persona in
                                let selected = learner.persona == persona
                                Button {
                                    store.playSoundEffect(.tap)
                                    WordwayHaptics.selection(enabled: learner.hapticsEnabled)
                                    store.setPersona(persona)
                                } label: {
                                    HStack(spacing: 10) {
                                        VStack(alignment: .leading, spacing: 2) {
                                            Text(persona.displayNameVi)
                                                .font(WordwayFonts.titleSmall)
                                                .foregroundColor(WordwayColors.inkPrimary)
                                            Text(persona.descriptionVi)
                                                .font(WordwayFonts.labelNav)
                                                .foregroundColor(WordwayColors.inkSecondary)
                                        }
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                        if selected {
                                            WordwayIcon(glyph: .check, tint: WordwayColors.actionGreenPrimary, size: 17)
                                        }
                                    }
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 10)
                                    .background(selected ? WordwayColors.heroPeachBg : WordwayColors.canvasCream)
                                    .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                                            .stroke(
                                                selected ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                                                lineWidth: selected ? 1.8 : 1.2
                                            )
                                    )
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        WordwayDivider()

                        Text("Mục tiêu hằng ngày")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        LazyVGrid(
                            columns: [GridItem(.adaptive(minimum: 84), spacing: 8)],
                            alignment: .leading,
                            spacing: 8
                        ) {
                            ForEach(dailyGoalOptions, id: \.self) { minutes in
                                let selected = Int(learner.dailyGoalMinutes) == minutes
                                WordwayTonalChip(text: "\(minutes) phút", selected: selected) {
                                    store.playSoundEffect(.tap)
                                    store.setDailyGoalMinutes(minutes)
                                }
                            }
                        }
                    }

                    // MARK: Group 2 — Âm thanh & Trải nghiệm
                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                        Text("Âm thanh & Trải nghiệm").font(WordwayFonts.titleLarge)

                        settingsToggleRow(
                            title: "Hiệu ứng âm thanh",
                            subtitle: "Âm thanh phản hồi khi trả lời đúng, lưu thẻ và hoàn thành bài học",
                            isOn: Binding(
                                get: { learner.soundEffectsEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: enabled,
                                        backgroundMusicEnabled: learner.backgroundMusicEnabled,
                                        hapticsEnabled: learner.hapticsEnabled
                                    )
                                    if enabled {
                                        store.playSoundEffect(.tap)
                                    }
                                }
                            )
                        )

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Nhạc nền vui nhộn",
                            subtitle: "Tự động tạm dừng khi phát âm mẫu hoặc ghi âm micro",
                            isOn: Binding(
                                get: { learner.backgroundMusicEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: learner.soundEffectsEnabled,
                                        backgroundMusicEnabled: enabled,
                                        hapticsEnabled: learner.hapticsEnabled
                                    )
                                }
                            )
                        )

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Rung phản hồi",
                            subtitle: "Phản hồi xúc giác khi chạm nút, đúng/sai và lưu thẻ",
                            isOn: Binding(
                                get: { learner.hapticsEnabled },
                                set: { enabled in
                                    store.setAudioPreferences(
                                        soundEffectsEnabled: learner.soundEffectsEnabled,
                                        backgroundMusicEnabled: learner.backgroundMusicEnabled,
                                        hapticsEnabled: enabled
                                    )
                                }
                            )
                        )

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Tự động phát âm",
                            subtitle: "Tự đọc câu trả lời song ngữ sau khi nhận diện từ vựng",
                            isOn: Binding(
                                get: { learner.ttsAutoPlay },
                                set: { enabled in
                                    store.setTtsPreferences(
                                        speechRate: learner.ttsSpeechRate,
                                        autoPlay: enabled
                                    )
                                }
                            )
                        )

                        WordwayDivider()

                        VStack(alignment: .leading, spacing: 8) {
                            Text("Tốc độ đọc TTS")
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                            WordwaySegmentedBar(
                                options: ttsRateOptions.map(\.label),
                                selectedIndex: selectedTtsRateIndex
                            ) { idx in
                                let chosenRate = ttsRateOptions[idx].rate
                                store.setTtsPreferences(
                                    speechRate: chosenRate,
                                    autoPlay: learner.ttsAutoPlay
                                )
                            }
                        }

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Rảnh tay",
                            subtitle: "Ưu tiên hỏi và nghe trả lời bằng giọng nói ít chạm màn hình",
                            isOn: Binding(
                                get: { learner.handsFree },
                                set: { store.setHandsFree($0) }
                            )
                        )

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Tự lưu thẻ",
                            subtitle: "Tự động lưu thẻ từ vựng mới khi nhận diện rõ ràng",
                            isOn: Binding(
                                get: { learner.autoSave },
                                set: { _ = store.core.learner.setAutoSave(enabled: $0) }
                            )
                        )
                    }

                    // MARK: Group 3 — AI & Gói ngoại tuyến
                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                        Text("AI & Gói ngoại tuyến").font(WordwayFonts.titleLarge)

                        Text("Chế độ xử lý")
                            .font(WordwayFonts.titleSmall)
                            .foregroundColor(WordwayColors.inkSecondary)

                        HStack(spacing: 8) {
                            WordwayTonalChip(
                                text: "Ngoại tuyến (trên máy)",
                                selected: store.learnerState.processingMode == ProcessingMode.offline || !store.endpointConfig.isCloudEnabled,
                                selectedBg: WordwayColors.actionGreenSoft,
                                selectedInk: WordwayColors.pamGoodInk
                            ) {
                                switch onEnum(of: store.core.learner.setProcessingMode(mode: ProcessingMode.offline)) {
                                case .succeeded:
                                    break
                                case .failed(let failed):
                                    store.lastErrorMessage = failed.messageVi
                                }
                            }
                            if store.endpointConfig.isCloudEnabled {
                                WordwayTonalChip(
                                    text: "AI đám mây",
                                    selected: store.learnerState.processingMode == ProcessingMode.cloud
                                ) {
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

                        if !store.endpointConfig.isCloudEnabled {
                            Text("Bản phát hành ngoại tuyến ưu tiên quyền riêng tư: mọi ảnh và giọng nói được xử lý trực tiếp trên máy.")
                                .font(WordwayFonts.bodySmall)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }

                        if store.learnerState.isCloudConsentActive || store.learnerState.processingMode == ProcessingMode.cloud {
                            WordwayGhostButton(
                                text: "Tắt AI đám mây & chỉ dùng ngoại tuyến",
                                isDanger: true
                            ) {
                                store.withdrawCloudConsent()
                            }
                        }

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Tiết kiệm pin",
                            subtitle: "Giảm độ phân giải ảnh chụp và chọn mức suy luận nhẹ hơn",
                            isOn: Binding(
                                get: { learner.batterySaver },
                                set: { _ = store.core.learner.setBatterySaver(enabled: $0) }
                            )
                        )

                        WordwayDivider()

                        settingsToggleRow(
                            title: "Tải gói bằng 4G/5G",
                            subtitle: "Cho phép tải gói AI ngoại tuyến khi không kết nối Wi-Fi",
                            isOn: Binding(
                                get: { store.modelPacksState.allowCellularDownload },
                                set: { store.core.modelPacks.setAllowCellularDownload(allowed: $0) }
                            )
                        )

                        WordwayDivider()

                        ModelPackSettingsSectionView(store: store)
                    }

                    // MARK: Group 4 — Moments & Quyền riêng tư
                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                        Text("Moments & Quyền riêng tư").font(WordwayFonts.titleLarge)

                        if enableMoments {
                            Button(action: onOpenMoments) {
                                HStack(spacing: 12) {
                                    WordwayIcon(glyph: .heart, tint: WordwayColors.actionOrangePrimary, size: 20, filled: true)
                                    VStack(alignment: .leading, spacing: 2) {
                                        Text("Moments & Vòng bạn bè")
                                            .font(WordwayFonts.titleSmall)
                                            .foregroundColor(WordwayColors.inkPrimary)
                                        Text("Quản lý tài khoản, bạn thân và thẻ chia sẻ")
                                            .font(WordwayFonts.labelNav)
                                            .foregroundColor(WordwayColors.inkSecondary)
                                    }
                                    Spacer()
                                    WordwayIcon(glyph: .forward, tint: WordwayColors.inkSecondary, size: 16)
                                }
                                .padding(12)
                                .background(WordwayColors.heroPeachBg)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                                        .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                            WordwayDivider()
                        }

                        let camStatus = cameraPermissionStatusVi
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Quyền Camera")
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                Text(camStatus.label)
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(camStatus.granted ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk)
                            }
                            Spacer()
                            if camStatus.granted {
                                WordwayPillTag(
                                    text: "Sẵn sàng",
                                    icon: .check,
                                    background: WordwayColors.actionGreenSoft,
                                    foreground: WordwayColors.pamGoodInk,
                                    borderColor: nil
                                )
                            } else {
                                WordwayTonalChip(
                                    text: store.cameraController.availability == .permissionDenied ? "Mở Cài đặt" : "Cấp quyền"
                                ) {
                                    if store.cameraController.availability == .permissionDenied {
                                        openSystemAppSettings()
                                    } else {
                                        store.cameraController.requestPermission()
                                    }
                                }
                            }
                        }

                        WordwayDivider()

                        let micStatus = micPermissionStatusVi
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Quyền Micro & Giọng nói")
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                Text(micStatus.label)
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(micStatus.granted ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk)
                            }
                            Spacer()
                            if micStatus.granted {
                                WordwayPillTag(
                                    text: "Sẵn sàng",
                                    icon: .check,
                                    background: WordwayColors.actionGreenSoft,
                                    foreground: WordwayColors.pamGoodInk,
                                    borderColor: nil
                                )
                            } else {
                                let isDenied = store.audioRecorder.availability == .denied
                                    || store.speechRecognizer.authorizationState == .denied
                                WordwayTonalChip(text: isDenied ? "Mở Cài đặt" : "Cấp quyền") {
                                    if isDenied {
                                        openSystemAppSettings()
                                    } else {
                                        store.audioRecorder.requestPermission { _ in
                                            store.speechRecognizer.requestAuthorization()
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // MARK: Group 5 — Thông tin & Pháp lý + Chẩn đoán nâng cao (Collapsed)
                    WordwayCard(cornerRadius: 22, padding: 16, showBottomLip: true) {
                        HStack {
                            Text("Thông tin & Pháp lý").font(WordwayFonts.titleLarge)
                            Spacer()
                            WordwayPillTag(
                                text: "v\(store.endpointConfig.appVersion)",
                                background: WordwayColors.surfaceTonal,
                                foreground: WordwayColors.inkSecondary,
                                borderColor: nil
                            )
                        }
                        Text("Phản hồi AI và chấm phát âm là công cụ hỗ trợ học tập, không thay thế chứng chỉ ngoại ngữ chính thức.")
                            .font(WordwayFonts.bodySmall)
                            .foregroundColor(WordwayColors.inkSecondary)
                        WordwaySecondaryButton(text: "Giấy phép mã nguồn mở & Mô hình", compact: true) {
                            showOssLicensesSheet = true
                        }
                        VStack(spacing: 2) {
                            if let privacyUrl = URL(string: WordwayEndpointConfig.privacyPolicyUrl()) {
                                WordwayGhostButton(text: "Chính sách bảo mật", icon: .forward) {
                                    openURL(privacyUrl)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            WordwayDivider()
                            if let termsUrl = URL(string: WordwayEndpointConfig.termsUrl()) {
                                WordwayGhostButton(text: "Điều khoản sử dụng", icon: .forward) {
                                    openURL(termsUrl)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                        }
                    }

                    // Collapsed-by-default Advanced Diagnostics
                    WordwayCard(cornerRadius: 20, padding: 16) {
                        Button {
                            withAnimation(.easeInOut(duration: 0.2)) {
                                showDiagnostics.toggle()
                            }
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Chẩn đoán thiết bị (Nâng cao)")
                                        .font(WordwayFonts.titleMedium)
                                        .foregroundColor(WordwayColors.inkPrimary)
                                    let rec = store.learnerState.recommendedProcessingMode == ProcessingMode.offline ? "Ngoại tuyến" : "AI đám mây"
                                    Text("Đề xuất hệ thống: \(rec)")
                                        .font(WordwayFonts.labelNav)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }
                                Spacer()
                                WordwayIcon(
                                    glyph: showDiagnostics ? .chevronUp : .chevronDown,
                                    tint: WordwayColors.inkSecondary,
                                    size: 16
                                )
                            }
                        }
                        .buttonStyle(.plain)

                        if showDiagnostics {
                            WordwayDivider()
                            if let assessment = store.learnerState.deviceAssessment {
                                Text("RAM \(assessment.capabilities.totalRamMb) MB · Khả dụng \(assessment.capabilities.availableMemoryMb) MB")
                                    .font(WordwayFonts.labelChip)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkSecondary)
                                if !assessment.limitations.isEmpty {
                                    let limitSummary = assessment.limitations
                                        .map { WordwayDisplayLabels.shared.deviceLimitationVi(limitation: $0) }
                                        .joined(separator: " · ")
                                    Text(limitSummary)
                                        .font(WordwayFonts.labelNav)
                                        .foregroundColor(WordwayColors.actionOrangeInk)
                                }
                            }
                            if let lastBench = learner.lastBenchmark {
                                let passed = lastBench.passedLatencyThreshold(
                                    maxAcceptableTtftMs: DeviceTierThresholds.companion.DEFAULT.maxAcceptableBenchmarkLatencyMs
                                )
                                HStack {
                                    Text("Hiệu năng đo gần nhất")
                                        .font(WordwayFonts.titleSmall)
                                    Spacer()
                                    WordwayPillTag(
                                        text: passed ? "Đạt chuẩn" : "Hơi chậm",
                                        background: passed ? WordwayColors.actionGreenSoft : WordwayColors.surfaceTonal,
                                        foreground: passed ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk,
                                        borderColor: nil
                                    )
                                }
                                ScrollView(.horizontal, showsIndicators: false) {
                                    HStack(spacing: 8) {
                                        WordwayPillTag(text: "TTFT \(lastBench.ttftMs) ms", background: WordwayColors.canvasCream, foreground: WordwayColors.inkPrimary)
                                            .monospacedDigit()
                                        WordwayPillTag(text: String(format: "Decode %.1f tok/s", lastBench.decodeTokensPerSec), background: WordwayColors.canvasCream, foreground: WordwayColors.inkPrimary)
                                            .monospacedDigit()
                                        WordwayPillTag(text: "RAM ~\(lastBench.ramUsedMb) MB", background: WordwayColors.canvasCream, foreground: WordwayColors.inkSecondary)
                                            .monospacedDigit()
                                    }
                                }
                            }
                            let isBenchmarkRunning: Bool = {
                                switch onEnum(of: store.modelPacksState.benchmark) {
                                case .running: return true
                                case .idle, .completed, .failed: return false
                                }
                            }()
                            switch onEnum(of: store.modelPacksState.benchmark) {
                            case .idle:
                                EmptyView()
                            case .running:
                                WordwayNoticeBanner(text: "Đang đo hiệu năng ngoại tuyến...")
                            case .completed(let completed):
                                WordwayNoticeBanner(text: completed.summaryVi, isError: !completed.passed)
                            case .failed(let failed):
                                WordwayNoticeBanner(text: failed.messageVi, isError: true)
                            }
                            if let activeCore = store.modelPacksState.activeCorePackDescriptor {
                                let packTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(
                                    packId: activeCore.id
                                )
                                WordwaySecondaryButton(
                                    text: isBenchmarkRunning
                                        ? "Đang đo hiệu năng..."
                                        : "Kiểm tra hiệu năng (\(packTitle))",
                                    compact: true,
                                    enabled: !isBenchmarkRunning
                                ) {
                                    switch onEnum(of: store.core.modelPacks.runBenchmark(packId: activeCore.id)) {
                                    case .started, .alreadyRunning:
                                        break
                                    case .notInstalled(let notInstalled):
                                        store.statusNotice = notInstalled.messageVi
                                    case .unavailable:
                                        store.statusNotice = "Thiết bị chưa hỗ trợ đo hiệu năng ngoại tuyến."
                                    case .failed(let failed):
                                        store.statusNotice = failed.messageVi
                                    }
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 112)
            }

            if showOssLicensesSheet {
                WordwayBottomSheetOverlay(
                    title: "Giấy phép mã nguồn mở",
                    subtitle: "Gemma 4, LiteRT-LM, thư viện mã nguồn mở & bộ chữ",
                    badgeIcon: .library,
                    headerTint: WordwayColors.heroMintBg,
                    onDismiss: { showOssLicensesSheet = false }
                ) {
                    Text(ossNoticeText)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                        .frame(maxWidth: .infinity, alignment: .leading)
                } footerContent: {
                    VStack(spacing: 0) {
                        WordwayDivider()
                        WordwayPrimaryButton(text: "Đóng", tone: .tangerine, compact: true) {
                            showOssLicensesSheet = false
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                    }
                }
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
        }
        .onChange(of: showOssLicensesSheet || showCloudConsentDialog || store.modelPacksState.activePrompt != nil) { _, presented in
            onSheetPresentedChanged(presented)
        }
    }

    @ViewBuilder
    private func settingsToggleRow(
        title: String,
        subtitle: String,
        isOn: Binding<Bool>
    ) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkPrimary)
                Text(subtitle)
                    .font(WordwayFonts.labelNav)
                    .foregroundColor(WordwayColors.inkSecondary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            WordwayToggle(isOn: isOn, accessibilityLabelText: title)
        }
    }
}

private struct ModelPackSettingsSectionView: View {
    var store: WordwayStore
    @State private var lastTestedTtsPackId: String? = nil

    private func statusBadge(for stage: PackStage) -> (text: String, bg: Color, fg: Color) {
        switch onEnum(of: stage) {
        case .installed:
            return ("Đã cài", WordwayColors.actionGreenSoft, WordwayColors.pamGoodInk)
        case .verifying:
            return ("Đang xác minh", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        case .downloading:
            return ("Đang tải", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        case .paused:
            return ("Tạm dừng", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        case .failed:
            return ("Lỗi tải", WordwayColors.dangerSoft, WordwayColors.dangerInk)
        case .mirrorUnavailable:
            return ("Chưa khả dụng", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        case .notDownloaded:
            return ("Chưa tải", WordwayColors.surfaceTonal, WordwayColors.actionOrangeInk)
        }
    }

    @ViewBuilder
    private func noticeBox(text: String, isError: Bool) -> some View {
        Text(text)
            .font(WordwayFonts.bodySmall)
            .foregroundColor(isError ? WordwayColors.dangerInk : WordwayColors.actionOrangeInk)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(isError ? WordwayColors.dangerSoft : WordwayColors.surfaceTonal)
            .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 12, style: .continuous)
                    .stroke(
                        isError ? WordwayColors.dangerInk.opacity(0.25) : WordwayColors.borderTonal,
                        lineWidth: 1
                    )
            )
    }

    private func startDownload(packId: String) {
        switch onEnum(of: store.core.modelPacks.downloadPack(packId: packId, allowCellularOverride: nil)) {
        case .started, .alreadyInstalled, .alreadyDownloading, .promptRequired:
            break
        case .failed(let failed):
            store.statusNotice = failed.messageVi
        }
    }

    private func pauseDownload(packId: String) {
        switch onEnum(of: store.core.modelPacks.pauseDownload(packId: packId)) {
        case .paused, .notDownloading:
            break
        case .failed(let failed):
            store.statusNotice = failed.messageVi
        }
    }

    private func removePack(packId: String) {
        switch onEnum(of: store.core.modelPacks.removePack(packId: packId)) {
        case .removed:
            break
        case .failed(let failed):
            store.statusNotice = failed.messageVi
        }
    }

    private func activateCorePack(packId: String) {
        switch onEnum(of: store.core.modelPacks.activateCorePack(packId: packId)) {
        case .activated:
            store.statusNotice = "Đã chuyển gói AI đang dùng."
        case .failed(let failed):
            store.statusNotice = failed.messageVi
        }
    }

    @ViewBuilder
    private func packCard(
        for item: ModelPackItemUi,
        isRecommended: Bool,
        isSpeechPack: Bool
    ) -> some View {
        let desc = item.descriptor
        let sizeLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: desc.sizeBytes)
        let packTitle = WordwayDisplayLabels.shared.offlinePackFriendlyTitleVi(packId: desc.id)
        let packSubtitle = WordwayDisplayLabels.shared.offlinePackFriendlySubtitleVi(packId: desc.id)
        let badge = statusBadge(for: item.stage)

        VStack(alignment: .leading, spacing: 10) {
            if isRecommended {
                WordwayPillTag(
                    text: "Khuyên dùng cho máy này",
                    icon: .star,
                    background: WordwayColors.actionGreenSoft,
                    foreground: WordwayColors.pamGoodInk,
                    borderColor: WordwayColors.actionGreenPrimary.opacity(0.35)
                )
            } else if isSpeechPack {
                let isAsr = desc.packRole == ModelPackRole.speechAsr
                HStack(spacing: 6) {
                    WordwayPillTag(
                        text: isAsr ? "Nhận dạng ASR" : "Giọng đọc TTS",
                        icon: isAsr ? .mic : .speaker,
                        background: WordwayColors.heroMintBg,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                    if !desc.licenseSpdx.isEmpty {
                        WordwayPillTag(
                            text: desc.licenseSpdx,
                            background: WordwayColors.surfaceTonal,
                            foreground: WordwayColors.actionOrangeInk,
                            borderColor: nil
                        )
                    }
                }
            }

            HStack(alignment: .center, spacing: 8) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(packTitle).font(WordwayFonts.titleSmall)
                    if isSpeechPack {
                        let extractedLabel = desc.extractedSizeBytes.map {
                            WordwayDisplayLabels.shared.formatBytesVi(bytes: $0.int64Value)
                        }
                        let sizeSummary: String = {
                            if desc.archiveFormat == ModelPackArchiveFormat.multiFileManifest && !desc.remoteFiles.isEmpty {
                                return "\(sizeLabel) · \(desc.remoteFiles.count) tệp"
                            }
                            if desc.archiveFormat == ModelPackArchiveFormat.zipArchive, let extractedLabel {
                                return "Tải \(sizeLabel) · Giải nén ~\(extractedLabel)"
                            }
                            return sizeLabel
                        }()
                        Text(sizeSummary)
                            .font(WordwayFonts.labelChip)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                        Text(packSubtitle)
                            .font(WordwayFonts.labelNav)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                    } else {
                        Text("\(sizeLabel) · \(packSubtitle)")
                            .font(WordwayFonts.labelNav)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                    }
                }
                Spacer()
                WordwayPillTag(
                    text: badge.text,
                    background: badge.bg,
                    foreground: badge.fg,
                    borderColor: nil
                )
            }

            switch onEnum(of: item.stage) {
            case .notDownloaded:
                let ctaLabel: String = {
                    if isSpeechPack && !desc.requiresCustomMirror {
                        return "Tải về"
                    }
                    return store.modelPacksState.allowCellularDownload ? "Tải xuống" : "Tải qua Wi-Fi"
                }()
                HStack(spacing: 10) {
                    WordwayPrimaryButton(text: ctaLabel, tone: .tangerine, compact: true) {
                        startDownload(packId: desc.id)
                    }
                }

            case .downloading(let dl):
                let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.downloadedBytes)
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: dl.totalBytes)
                let statusTail = WordwayUiTextFormatters.shared.formatPackDownloadStatusVi(
                    statusDetailVi: dl.statusDetailVi ?? item.statusDetailVi,
                    speedBytesPerSec: dl.speedBytesPerSec,
                    etaSeconds: dl.etaSeconds
                )
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                Text("\(item.percent)% · \(downloadedLabel) / \(totalLabel) · \(statusTail)")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)

                HStack(spacing: 10) {
                    WordwaySecondaryButton(text: "Tạm dừng", compact: true) {
                        pauseDownload(packId: desc.id)
                    }
                }

            case .verifying(let verifying):
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: verifying.totalBytes)
                let detail = verifying.statusDetailVi ?? item.statusDetailVi
                let verifyPrompt: String = {
                    if let cleaned = detail?.trimmingCharacters(in: .whitespacesAndNewlines), !cleaned.isEmpty {
                        return WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(statusDetailVi: cleaned)
                    }
                    if desc.archiveFormat == ModelPackArchiveFormat.zipArchive {
                        return "Đang xác minh & giải nén (\(totalLabel))..."
                    }
                    if desc.archiveFormat == ModelPackArchiveFormat.multiFileManifest {
                        return "Đang xác minh & hoàn tất gói (\(totalLabel))..."
                    }
                    return WordwayUiTextFormatters.shared.formatPackVerifyStatusVi(statusDetailVi: nil)
                }()
                WordwayProgressBar(
                    progress: 1.0,
                    fillColor: WordwayColors.actionGreenPrimary
                )
                Text(verifyPrompt)
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.pamGoodInk)

                HStack(spacing: 10) {
                    WordwaySecondaryButton(text: "Tạm dừng", compact: true) {
                        pauseDownload(packId: desc.id)
                    }
                }

            case .paused(let paused):
                let downloadedLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: paused.downloadedBytes)
                let totalLabel = WordwayDisplayLabels.shared.formatBytesVi(bytes: paused.totalBytes)
                WordwayProgressBar(
                    progress: min(1.0, max(0.0, Double(item.progressFraction))),
                    fillColor: WordwayColors.brandTangerine
                )
                Text("\(item.percent)% · Đã lưu \(downloadedLabel) / \(totalLabel)")
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(WordwayColors.inkSecondary)

                HStack(spacing: 10) {
                    WordwayPrimaryButton(text: "Tiếp tục tải", tone: .tangerine, compact: true) {
                        startDownload(packId: desc.id)
                    }
                    WordwayGhostButton(text: "Hủy & xóa tạm", isDanger: true) {
                        removePack(packId: desc.id)
                    }
                }

            case .installed(let installed):
                VStack(alignment: .leading, spacing: 8) {
                    HStack(spacing: 8) {
                        if desc.tier == ModelPackTier.coreOffline {
                            if installed.isActiveCore {
                                WordwayPillTag(
                                    text: "Đang dùng",
                                    icon: .check,
                                    background: WordwayColors.actionGreenSoft,
                                    foreground: WordwayColors.pamGoodInk,
                                    borderColor: WordwayColors.actionGreenPrimary
                                )
                            } else {
                                WordwayPrimaryButton(text: "Kích hoạt", tone: .success, compact: true) {
                                    activateCorePack(packId: desc.id)
                                }
                            }
                        } else if desc.packRole == ModelPackRole.speechTts {
                            let isSelectedTts = store.learnerState.learner.preferredTtsPackId == desc.id
                            if isSelectedTts {
                                WordwayPillTag(
                                    text: "Đang chọn",
                                    icon: .check,
                                    background: WordwayColors.actionGreenSoft,
                                    foreground: WordwayColors.pamGoodInk,
                                    borderColor: WordwayColors.actionGreenPrimary
                                )
                            } else {
                                WordwayPrimaryButton(text: "Chọn giọng đọc", tone: .success, compact: true) {
                                    _ = store.core.learner.setPreferredTtsPackId(packId: desc.id)
                                    store.statusNotice = "Đã chọn giọng đọc ngoại tuyến."
                                }
                            }
                        } else if desc.packRole == ModelPackRole.speechAsr {
                            WordwayPillTag(
                                text: "Sẵn sàng",
                                icon: .check,
                                background: WordwayColors.actionGreenSoft,
                                foreground: WordwayColors.pamGoodInk,
                                borderColor: WordwayColors.actionGreenPrimary
                            )
                        }
                        Spacer()
                        WordwayGhostButton(text: "Gỡ gói", icon: .trash, isDanger: true) {
                            removePack(packId: desc.id)
                        }
                    }

                    if desc.packRole == ModelPackRole.speechTts {
                        let isTestingThisPack = lastTestedTtsPackId == desc.id && store.isPreviewTtsActive()
                        WordwaySecondaryButton(
                            text: "Nghe thử",
                            icon: .speaker,
                            compact: true,
                            borderColor: isTestingThisPack ? WordwayColors.actionOrangePrimary : WordwayColors.borderCrisp,
                            inkColor: isTestingThisPack ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary
                        ) {
                            store.playSoundEffect(.tap)
                            WordwayHaptics.selection(enabled: store.learnerState.learner.hapticsEnabled)
                            lastTestedTtsPackId = desc.id
                            store.previewInstalledTtsPack(packId: desc.id)
                        }
                        .overlay(
                            WordwayTtsPulseRing(
                                active: isTestingThisPack,
                                shape: RoundedRectangle(cornerRadius: 16, style: .continuous),
                                tint: WordwayColors.actionOrangePrimary
                            )
                            .padding(.bottom, 3)
                        )
                        let engineUsed = store.lastTtsEngineUsed
                        let fallbackReason = store.lastOnnxTtsFallbackReason
                        if engineUsed == desc.id && (fallbackReason?.isEmpty ?? true) {
                            noticeBox(
                                text: "Đang phát bằng giọng đọc ONNX ngoại tuyến (\(desc.id)).",
                                isError: false
                            )
                        } else if let reason = fallbackReason, !reason.isEmpty {
                            noticeBox(
                                text: "Đang dùng giọng hệ thống (Apple TTS) · \(reason)",
                                isError: false
                            )
                        } else if engineUsed == "system" && lastTestedTtsPackId == desc.id {
                            noticeBox(
                                text: "Đang dùng giọng hệ thống (Apple TTS) cho lần nghe thử gần nhất.",
                                isError: false
                            )
                        }
                    } else if desc.packRole == ModelPackRole.speechAsr {
                        let engineUsed = store.lastAsrEngineUsed
                        let fallbackReason = store.lastOnnxAsrFallbackReason
                        if engineUsed == desc.id && (fallbackReason?.isEmpty ?? true) {
                            noticeBox(
                                text: "Đang nhận dạng bằng ONNX ngoại tuyến (\(desc.id)).",
                                isError: false
                            )
                        } else if let reason = fallbackReason, !reason.isEmpty {
                            noticeBox(
                                text: "Đang dùng nhận dạng hệ thống (Apple Speech) · \(reason)",
                                isError: false
                            )
                        }
                    }
                }

            case .failed(let failed):
                if failed.downloadedBytes > 0 {
                    WordwayProgressBar(
                        progress: min(1.0, max(0.0, Double(item.progressFraction))),
                        fillColor: WordwayColors.brandTangerine
                    )
                }
                noticeBox(text: failed.messageVi, isError: true)

                HStack(spacing: 10) {
                    WordwayPrimaryButton(text: "Thử tải lại", tone: .tangerine, compact: true) {
                        startDownload(packId: desc.id)
                    }
                    if failed.downloadedBytes > 0 {
                        WordwayGhostButton(text: "Hủy & xóa tạm", isDanger: true) {
                            removePack(packId: desc.id)
                        }
                    }
                }

            case .mirrorUnavailable(let unavailable):
                noticeBox(text: unavailable.noticeVi, isError: false)
                HStack(spacing: 10) {
                    WordwaySecondaryButton(text: "Chưa khả dụng", compact: true, enabled: false) {}
                }
            }
        }
        .padding(14)
        .background(WordwayColors.canvasCream)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(
                    isRecommended ? WordwayColors.actionGreenPrimary.opacity(0.45) : WordwayColors.borderCrisp,
                    lineWidth: isRecommended ? 1.8 : 1.2
                )
        )
    }

    var body: some View {
        let recommendedPackId = store.learnerState.recommendedOfflinePackId

        VStack(alignment: .leading, spacing: 12) {
            Text("Gói AI ngoại tuyến")
                .font(WordwayFonts.titleSmall)
                .foregroundColor(WordwayColors.inkSecondary)

            ForEach(store.modelPacksState.visibleV1Items, id: \.descriptor.id) { item in
                packCard(
                    for: item,
                    isRecommended: item.descriptor.id == recommendedPackId,
                    isSpeechPack: false
                )
            }

            if !store.modelPacksState.speechPackItems.isEmpty {
                WordwayDivider()

                VStack(alignment: .leading, spacing: 4) {
                    Text("Gói giọng nói ngoại tuyến (ONNX)")
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                    Text("Tùy chọn tải giọng đọc và nhận dạng giọng nói ngay trên máy. Khi chưa tải hoặc bộ nhớ thấp, ứng dụng tự động dùng giọng đọc và nhận dạng hệ thống.")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkSecondary)
                }

                ForEach(store.modelPacksState.speechPackItems, id: \.descriptor.id) { item in
                    packCard(
                        for: item,
                        isRecommended: false,
                        isSpeechPack: true
                    )
                }
            }
        }
    }
}

#if canImport(UIKit)
private struct IosCardCameraPickerView: UIViewControllerRepresentable {
    let onCapture: (UIImage) -> Void
    let onCancel: () -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(onCapture: onCapture, onCancel: onCancel)
    }

    func makeUIViewController(context: Context) -> UIImagePickerController {
        let picker = UIImagePickerController()
        picker.sourceType = .camera
        picker.allowsEditing = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIImagePickerController, context: Context) {}

    final class Coordinator: NSObject, UINavigationControllerDelegate, UIImagePickerControllerDelegate {
        let onCapture: (UIImage) -> Void
        let onCancel: () -> Void

        init(onCapture: @escaping (UIImage) -> Void, onCancel: @escaping () -> Void) {
            self.onCapture = onCapture
            self.onCancel = onCancel
        }

        func imagePickerController(
            _ picker: UIImagePickerController,
            didFinishPickingMediaWithInfo info: [UIImagePickerController.InfoKey: Any]
        ) {
            if let image = info[.originalImage] as? UIImage {
                onCapture(image)
            } else {
                onCancel()
            }
        }

        func imagePickerControllerDidCancel(_ picker: UIImagePickerController) {
            onCancel()
        }
    }
}
#endif

