import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

private enum CardsSubSection: String, CaseIterable, Identifiable {
    case collection = "Bộ sưu tập"
    case review = "Ôn tập"

    var id: String { rawValue }
}

private enum MomentsSection: String, CaseIterable, Identifiable {
    case circle = "Vòng bạn bè"
    case discover = "Discover"

    var id: String { rawValue }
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
    @ObservedObject var store: WordwayStore
    @State private var showSplash: Bool = true
    @State private var activeTab: WordwayNavTab = .camera
    @State private var cardsSection: CardsSubSection = .collection
    @State private var showSettings: Bool = false
    @State private var isPlayImmersive: Bool = false
    @State private var isCameraDarkStage: Bool = true
    @State private var isCameraSheetOpen: Bool = false
    @State private var isModalSheetPresented: Bool = false

    var body: some View {
        if showSplash {
            WordwayLoadingScreen(
                pose: .camera,
                subtitle: "Học từ từ thế giới quanh bạn",
                statusText: "Đang khởi động Wordway...",
                durationSeconds: 0.9,
                allowTapSkip: true,
                showViewfinderBrackets: true
            ) {
                showSplash = false
            }
        } else {
            let isDarkTop = !showSettings && activeTab == .camera && isCameraDarkStage

            ZStack(alignment: .bottom) {
                (isDarkTop ? WordwayColors.cameraDark : WordwayColors.sunlitCream).ignoresSafeArea()
                if showSettings {
                PacksSettingsTabView(store: store, onBack: { showSettings = false })
            } else {
                VStack(spacing: 0) {
                    if let coreError = store.uiState.lastError {
                        WordwayNoticeBanner(
                            text: "\(coreError)",
                            isError: true,
                            actionLabel: "Đóng",
                            onAction: { store.viewModel.dismissError() }
                        )
                        .padding(.horizontal, 16)
                        .padding(.top, 8)
                    }

                    Group {
                        switch activeTab {
                        case .home:
                            HomeTabView(
                                store: store,
                                onOpenSettings: { showSettings = true },
                                onOpenReview: {
                                    cardsSection = .review
                                    activeTab = .cards
                                },
                                onOpenCollection: {
                                    cardsSection = .collection
                                    activeTab = .cards
                                },
                                onOpenCamera: { activeTab = .camera }
                            )
                        case .cards:
                            VStack(spacing: 0) {
                                CardsSegmentedHeader(
                                    selected: $cardsSection,
                                    dueCount: Int(store.uiState.dueReviewCount)
                                )
                                if cardsSection == .collection {
                                    CollectionTabView(
                                        store: store,
                                        onStartReview: { cardsSection = .review },
                                        onSheetPresentedChanged: { isModalSheetPresented = $0 }
                                    )
                                } else {
                                    ReviewTabView(
                                        store: store,
                                        audioRecorder: store.audioRecorder,
                                        onOpenCamera: { activeTab = .camera },
                                        onOpenPlay: { activeTab = .play }
                                    )
                                }
                            }
                        case .camera:
                            AskTabView(
                                store: store,
                                cameraController: store.cameraController,
                                audioRecorder: store.audioRecorder,
                                speechRecognizer: store.speechRecognizer,
                                onOpenSettings: { showSettings = true },
                                onDarkStageChanged: { isCameraDarkStage = $0 },
                                onResultsSheetOpenChanged: { isCameraSheetOpen = $0 },
                                onSheetPresentedChanged: { isModalSheetPresented = $0 }
                            )
                        case .play:
                            ProgressPlayTabView(
                                store: store,
                                audioRecorder: store.audioRecorder,
                                onImmersiveChanged: { isPlayImmersive = $0 }
                            )
                        case .moments:
                            MomentsTabView(
                                store: store,
                                onOpenCamera: { activeTab = .camera },
                                onOpenPlay: { activeTab = .play }
                            )
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                }

                if !(activeTab == .play && isPlayImmersive) && !isModalSheetPresented {
                    let scrimColor = (isDarkTop && !isCameraSheetOpen)
                        ? WordwayColors.cameraDark.opacity(0.85)
                        : WordwayColors.canvasCream.opacity(0.96)
                    VStack(spacing: 0) {
                        WordwayPillBottomBar(
                            activeTab: $activeTab,
                            dueReviewCount: Int(store.uiState.dueReviewCount)
                        )
                    }
                    .background(
                        LinearGradient(
                            colors: [.clear, scrimColor],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                }
                }
            }
        }
    }
}

private struct CardsSegmentedHeader: View {
    @Binding var selected: CardsSubSection
    let dueCount: Int

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            WordwayWordmark(fontSize: 24)
            WordwaySegmentedBar(
                options: [
                    CardsSubSection.collection.rawValue,
                    dueCount > 0 ? "\(CardsSubSection.review.rawValue) (\(dueCount))" : CardsSubSection.review.rawValue
                ],
                selectedIndex: selected == .collection ? 0 : 1,
                onSelectIndex: { idx in
                    selected = idx == 0 ? .collection : .review
                }
            )
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(WordwayColors.canvasCream)
    }
}

struct HomeTabView: View {
    @ObservedObject var store: WordwayStore
    var onOpenSettings: () -> Void
    var onOpenReview: () -> Void
    var onOpenCollection: () -> Void
    var onOpenCamera: () -> Void

    @State private var window: ProgressWindow = .days7

    var body: some View {
        let snap = store.viewModel.progressSnapshot()
        let recentCards = Array(
            store.viewModel.collection(
                filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
            ).prefix(6)
        )
        let savedTotal = Int(snap.savedCardsTotal)
        let mastered = Int(snap.masteredCardsCount)
        let learning = Int(snap.learningCardsCount + snap.newCardsCount)
        let retentionPct = savedTotal > 0 ? min(100, max(0, (mastered * 100) / savedTotal)) : 0
        let cells = snap.heatmapLast30Days
        let windowSlice = Array(cells.suffix(window.rawValue))
        let activeDays = windowSlice.filter { $0.isLearningDay }.count
        let weeklyCells = Array(cells.suffix(7))

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: false, showCornerBlobs: true, showSparkles: true)

            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    HStack {
                        VStack(alignment: .leading, spacing: 3) {
                            WordwayWordmark(fontSize: 27, showRays: true, showOrangeEmblem: true)
                            let trackText = store.uiState.activeTrack.map {
                                "\($0.targetLanguage.isoCode.uppercased()) · Trình độ \($0.level.name)"
                            } ?? "Chưa chọn ngôn ngữ học"
                            let aiText = store.uiState.processingMode == ProcessingMode.offline ? "Ngoại tuyến" : "AI đám mây"
                            Text("Học từ từ thế giới quanh bạn · \(trackText) · \(aiText)")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        Spacer()
                        WordwayIconButton(
                            glyph: .settings,
                            size: 46,
                            cornerRadius: 15,
                            accessibilityLabelText: "Cài đặt",
                            action: onOpenSettings
                        )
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

                        HStack(spacing: 8) {
                            HomeStatWell(value: "\(savedTotal)", label: "Từ đã lưu", accent: WordwayColors.inkPrimary)
                            HomeStatWell(
                                value: "\(mastered)",
                                label: "Đã nhớ",
                                accent: WordwayColors.actionGreenPrimary,
                                badgeKind: .check
                            )
                            HomeStatWell(
                                value: "\(learning)",
                                label: "Đang học",
                                accent: WordwayColors.actionOrangePrimary,
                                badgeKind: .sprout
                            )
                        }

                        HStack(alignment: .center, spacing: 10) {
                            VStack(alignment: .leading, spacing: 6) {
                                Text("Thẻ đã ôn mỗi ngày")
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
                                .frame(width: 1.5, height: 104)

                            VStack(alignment: .leading, spacing: 4) {
                                Text("Nhớ sau \(window.labelVi)")
                                    .font(WordwayFonts.labelNav)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                HStack(alignment: .bottom, spacing: 6) {
                                    VStack(alignment: .leading, spacing: 6) {
                                        Text("\(retentionPct)%")
                                            .font(WordwayFonts.headlineLarge)
                                            .monospacedDigit()
                                            .foregroundColor(WordwayColors.inkPrimary)
                                        WordwayProgressBar(
                                            progress: Double(retentionPct) / 100.0,
                                            fillColor: WordwayColors.actionGreenPrimary,
                                            height: 10
                                        )
                                        Text("\(activeDays)/\(window.rawValue) ngày")
                                            .font(WordwayFonts.labelNav)
                                            .monospacedDigit()
                                            .foregroundColor(WordwayColors.inkSecondary)
                                    }
                                    WordwayMascotView(pose: .book, height: 66, animated: true, showShadow: false)
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                        .padding(12)
                        .background(WordwayColors.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 18, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )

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
                                .overlay(
                                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                                        .stroke(WordwayColors.borderTonal, lineWidth: 1.5)
                                )
                            }
                            .buttonStyle(.plain)
                        }

                        let due = Int(store.uiState.dueReviewCount)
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
                                WordwayMascotView(pose: .camera, height: 108, animated: true, showShadow: true, showSparkles: true)
                                Text("Chụp vật đầu tiên quanh bạn nhé!").font(WordwayFonts.titleMedium)
                                Text("Bé Cam sẽ nhận diện đồ vật, giải thích song ngữ và lưu thành thẻ từ vựng kèm ảnh thật.")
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
                            Button(action: onOpenCollection) {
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

                WordwayCard(cornerRadius: 20, padding: 16) {
                    HStack {
                        Text("Cột mốc cá nhân").font(WordwayFonts.titleLarge)
                        Spacer()
                        WordwayPillTag(text: snap.cefrEstimate.rangeLabel)
                    }
                    Text(snap.cefrEstimate.disclaimerVi)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(WordwayColors.inkSecondary)
                    ForEach(snap.milestones, id: \.id) { m in
                        HStack(spacing: 8) {
                            if m.unlocked {
                                WordwayIcon(glyph: .check, tint: WordwayColors.pamGoodInk, size: 16)
                            } else {
                                Circle()
                                    .stroke(WordwayColors.borderInteractive, lineWidth: 1.8)
                                    .frame(width: 14, height: 14)
                            }
                            Text(m.titleVi)
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkPrimary)
                            Spacer()
                            Text("\(m.currentValue)/\(m.targetValue)")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(m.unlocked ? WordwayColors.pamGoodInk : WordwayColors.inkSecondary)
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .background(m.unlocked ? WordwayColors.actionGreenSoft : WordwayColors.canvasCream)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                    }
                }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 116)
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
        .padding(.vertical, 10)
        .background(WordwayColors.surfaceElevated)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }
}

private struct WeeklyBarChartView: View {
    let cells: [HeatmapCell]
    private let labels = ["T2", "T3", "T4", "T5", "T6", "T7", "CN"]

    var body: some View {
        let counts: [Int] = {
            let mapped = cells.map { Int($0.recallsCompleted + $0.cardsSaved) }
            if mapped.count >= 7 { return Array(mapped.suffix(7)) }
            return Array(repeating: 0, count: 7 - mapped.count) + mapped
        }()
        let maxVal = max(1, counts.max() ?? 1)

        HStack(alignment: .bottom, spacing: 5) {
            ForEach(0..<7, id: \.self) { idx in
                let value = counts[idx]
                let isSunday = idx == 6
                let ratio = value == 0 ? 0.22 : (0.34 + 0.66 * (Double(value) / Double(maxVal)))
                let barColor: Color = {
                    if value > 0 && isSunday { return WordwayColors.brandTangerine }
                    if value > 0 { return WordwayColors.actionGreenPrimary }
                    if isSunday { return WordwayColors.blobPeach }
                    return WordwayColors.borderCrisp
                }()
                VStack(spacing: 5) {
                    RoundedRectangle(cornerRadius: 6, style: .continuous)
                        .fill(barColor)
                        .frame(width: 12, height: CGFloat(46.0 * ratio))
                    Text(labels[idx])
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(isSunday ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary)
                }
                .frame(maxWidth: .infinity)
            }
        }
        .frame(height: 70, alignment: .bottom)
    }
}

struct CollectionTabView: View {
    @ObservedObject var store: WordwayStore
    var onStartReview: () -> Void = {}
    var onSheetPresentedChanged: (Bool) -> Void = { _ in }

    @State private var manualTerm: String = ""
    @State private var manualSense: String = ""
    @State private var manualTopic: String = "Đời sống"
    @State private var showManualForm: Bool = false

    var body: some View {
        let cards = store.viewModel.collection(
            filter: CollectionFilter(tripId: nil, topicId: nil, mastery: nil, completeness: nil)
        )
        ZStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    WordwayCard(cornerRadius: 20, padding: 16, showBottomLip: true) {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("\(store.uiState.savedCardCount) thẻ trong bộ sưu tập")
                                    .font(WordwayFonts.titleMedium)
                                    .monospacedDigit()
                                Text("Đã nhớ \(store.uiState.masteredCardCount) thẻ")
                                    .font(WordwayFonts.labelChip)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.actionGreenPrimary)
                            }
                            Spacer()
                            if store.uiState.dueReviewCount > 0 {
                                Button(action: onStartReview) {
                                    WordwayPillTag(
                                        text: "Ôn \(store.uiState.dueReviewCount) thẻ",
                                        icon: .forward,
                                        background: WordwayColors.actionGreenPrimary,
                                        foreground: WordwayColors.inkOnDark,
                                        borderColor: nil
                                    )
                                }
                                .buttonStyle(.plain)
                            }
                        }

                        WordwayPrimaryButton(
                            text: "Tạo thẻ mới",
                            icon: .plus,
                            tone: .tangerine,
                            compact: true
                        ) {
                            showManualForm = true
                        }
                    }

                if cards.isEmpty {
                    WordwayCard(
                        cornerRadius: 24,
                        padding: 22,
                        background: WordwayColors.heroPeachBg,
                        borderColor: WordwayColors.borderTonal,
                        showBottomLip: true,
                        lipColor: WordwayColors.blobPeach
                    ) {
                        VStack(spacing: 10) {
                            WordwayMascotView(pose: .cards, height: 104, animated: true, showShadow: true, showSparkles: true)
                            Text("Chưa có thẻ phù hợp").font(WordwayFonts.titleMedium)
                            Text("Chụp vật thể bằng nút Camera giữa hoặc tự tạo thẻ mới ở phía trên nhé!")
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkSecondary)
                                .multilineTextAlignment(.center)
                        }
                        .frame(maxWidth: .infinity)
                    }
                } else {
                    ForEach(cards, id: \.id) { card in
                        WordwayCard(cornerRadius: 20, padding: 14, showBottomLip: true) {
                            HStack(spacing: 12) {
                                WordwayPhotoVisual(
                                    photoUri: card.coverPhoto?.uri,
                                    label: "\(card.photos.count) ảnh",
                                    height: 82,
                                    cornerRadius: 12
                                )
                                .frame(width: 82)

                                VStack(alignment: .leading, spacing: 4) {
                                    HStack {
                                        Text(card.term)
                                            .font(WordwayFonts.titleLarge)
                                            .foregroundColor(WordwayColors.inkPrimary)
                                            .lineLimit(1)
                                        Spacer()
                                        WordwayIconButton(
                                            glyph: .speaker,
                                            size: 40,
                                            cornerRadius: 12,
                                            faceColor: WordwayColors.surfaceTonal,
                                            borderColor: WordwayColors.borderTonal,
                                            lipColor: WordwayColors.borderCrisp,
                                            tint: WordwayColors.actionOrangeInk
                                        ) {
                                            let iso = store.uiState.activeTrack?.targetLanguage.isoCode ?? "en"
                                            let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
                                            store.tts.speak(text: card.term, language: lang)
                                        }
                                    }
                                    if let phonetic = card.phonetic, !phonetic.isEmpty {
                                        Text(phonetic)
                                            .font(WordwayFonts.bodySmall)
                                            .foregroundColor(WordwayColors.inkTertiary)
                                    }
                                    Text(card.sense ?? "Chưa có nghĩa")
                                        .font(WordwayFonts.bodyMedium)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .lineLimit(2)
                                }
                            }

                            WordwayDivider()

                            HStack {
                                let mastered = card.mastery == Mastery.mastered
                                WordwayPillTag(
                                    text: mastered ? "Đã nhớ" : (card.mastery == Mastery.learning ? "Đang học" : "Mới"),
                                    background: mastered ? WordwayColors.actionGreenSoft : WordwayColors.surfaceTonal,
                                    foreground: mastered ? WordwayColors.pamGoodInk : WordwayColors.actionOrangeInk,
                                    borderColor: nil
                                )
                                Spacer()
                                Text("\(card.photos.count) ảnh")
                                    .font(WordwayFonts.labelNav)
                                    .monospacedDigit()
                                    .foregroundColor(WordwayColors.inkTertiary)
                            }
                        }
                    }
                }
                }
                .padding(.horizontal, 16)
                .padding(.top, 8)
                .padding(.bottom, 116)
            }
            .background(WordwayColors.canvasCream)

            if showManualForm {
                WordwayBottomSheetOverlay(
                    title: "Tự tạo thẻ mới",
                    subtitle: "Thêm từ vựng vào bộ sưu tập và lịch ôn tập ngay lập tức",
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
                                enabled: !manualTerm.trimmingCharacters(in: .whitespaces).isEmpty
                                    && !manualSense.trimmingCharacters(in: .whitespaces).isEmpty,
                                compact: true
                            ) {
                                _ = store.viewModel.createManualCard(
                                    input: ManualCardInput(
                                        term: manualTerm.trimmingCharacters(in: .whitespaces),
                                        sense: manualSense.trimmingCharacters(in: .whitespaces),
                                        partOfSpeech: PartOfSpeech.noun,
                                        phonetic: nil,
                                        example: nil,
                                        topicName: manualTopic.trimmingCharacters(in: .whitespaces).isEmpty ? nil : manualTopic,
                                        tripId: nil,
                                        difficulty: Difficulty.a2,
                                        photoUri: nil
                                    ),
                                    resolution: DuplicateResolutionPromptOnSenseMismatch.shared
                                )
                                manualTerm = ""
                                manualSense = ""
                                showManualForm = false
                            }
                        }
                        .padding(.horizontal, 20)
                        .padding(.vertical, 14)
                    }
                }
            }
        }
        .onChange(of: showManualForm) { presented in
            onSheetPresentedChanged(presented)
        }
    }
}

struct ReviewTabView: View {
    @ObservedObject var store: WordwayStore
    @ObservedObject var audioRecorder: IosAudioRecorderAdapter
    var onOpenCamera: () -> Void = {}
    var onOpenPlay: () -> Void = {}
    @State private var revealed: Bool = false
    @State private var wordCheckInput: String = ""
    @State private var pronunciationMessage: String?
    @State private var isRecordingPronunciation: Bool = false

    private func handlePronunciationCapture(cardId: String) {
        if isRecordingPronunciation {
            isRecordingPronunciation = false
            let rec = audioRecorder.stopRecording()
            Task {
                await evaluatePronunciation(cardId: cardId, audioUri: rec.audioUri ?? "file:///tmp/practice.wav")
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
        let startedLive = audioRecorder.startRecording()
        if startedLive {
            isRecordingPronunciation = true
            pronunciationMessage = "Đang ghi âm phát âm... Chạm lại để chấm ngay."
            DispatchQueue.main.asyncAfter(deadline: .now() + 2.4) {
                if isRecordingPronunciation {
                    isRecordingPronunciation = false
                    let rec = audioRecorder.stopRecording()
                    Task {
                        await evaluatePronunciation(
                            cardId: cardId,
                            audioUri: rec.audioUri ?? "file:///tmp/practice.wav"
                        )
                    }
                }
            }
        } else {
            Task {
                await evaluatePronunciation(cardId: cardId, audioUri: "file:///tmp/practice.wav")
            }
        }
    }

    private func evaluatePronunciation(cardId: String, audioUri: String) async {
        guard let fb = await store.evaluateCardPronunciation(cardId: cardId, audioUri: audioUri) else {
            pronunciationMessage = "Chưa chấm được phát âm — thử đọc lại nhé."
            return
        }
        if let bandFb = fb as? PronunciationFeedbackBandEvaluated {
            pronunciationMessage = "Kết quả: \(bandFb.bandLabelVi)"
        } else if let wrong = fb as? PronunciationFeedbackWrongWordSpoken {
            pronunciationMessage = wrong.messageVi
        } else if let quality = fb as? PronunciationFeedbackAudioQualityRejected {
            pronunciationMessage = quality.messageVi
        } else if let ool = fb as? PronunciationFeedbackOutOfLexicon {
            pronunciationMessage = ool.messageVi
        } else if let notCal = fb as? PronunciationFeedbackLanguageNotCalibrated {
            pronunciationMessage = notCal.messageVi
        } else if let offline = fb as? PronunciationFeedbackOfflinePamUnavailable {
            pronunciationMessage = offline.messageVi
        }
    }

    var body: some View {
        let queue = store.viewModel.reviewQueue(limit: nil)
        let capability = store.viewModel.pronunciationCapability()

        ScrollView {
            VStack(spacing: 16) {
                WordwayProgressBar(progress: queue.isEmpty ? 1.0 : 0.25, fillColor: WordwayColors.actionGreenPrimary)

                HStack {
                    WordwayPillTag(text: "Đến hạn: \(queue.count) thẻ")
                    Spacer()
                    WordwayPillTag(
                        text: "Chuỗi \(store.uiState.streakCount) ngày",
                        icon: .star,
                        background: WordwayColors.actionGreenSoft,
                        foreground: WordwayColors.pamGoodInk,
                        borderColor: nil
                    )
                }

                if let card = queue.first {
                    WordwayCard(cornerRadius: 28, padding: 20, showBottomLip: true, lipDepth: 5) {
                        WordwayPhotoVisual(
                            photoUri: card.coverPhoto?.uri,
                            label: "Ảnh gợi nhớ ngữ cảnh",
                            height: 176,
                            cornerRadius: 16
                        )

                        Text(card.term)
                            .font(WordwayFonts.headlineLarge)
                            .foregroundColor(WordwayColors.inkPrimary)

                        if !revealed {
                            WordwayPrimaryButton(text: "Hiện nghĩa và câu ví dụ", tone: .tangerine) {
                                revealed = true
                            }
                        } else {
                            if let phonetic = card.phonetic, !phonetic.isEmpty {
                                Text(phonetic)
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkTertiary)
                            }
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
                                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                            )

                            if capability == PronunciationCapability.listenAndRepeatOnly {
                                Text("Chấm phát âm hiện hỗ trợ tiếng Anh — hãy nghe mẫu và nhắc lại nhé.")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                            } else if capability == PronunciationCapability.wordCheckOnlyOffline {
                                VStack(spacing: 10) {
                                    WordwayTextField(
                                        label: "Kiểm tra nhận từ ngoại tuyến",
                                        placeholder: "Gõ từ bạn vừa đọc...",
                                        text: $wordCheckInput
                                    )
                                    WordwaySecondaryButton(text: "Kiểm tra từ", compact: true) {
                                        let wc = store.viewModel.evaluateWordCheck(
                                            cardId: card.id,
                                            spokenTranscript: wordCheckInput
                                        )
                                        if let ok = wc as? CoreResultSuccess<WordCheckOutcome>, let value = ok.value {
                                            pronunciationMessage = value.matched
                                                ? "Khớp từ '\(card.term)'!"
                                                : "Chưa khớp '\(card.term)', thử đọc lại nhé."
                                        }
                                    }
                                }
                            } else {
                                HStack(spacing: 10) {
                                    WordwaySecondaryButton(text: "Nghe mẫu", icon: .speaker, compact: true) {
                                        let iso = store.uiState.activeTrack?.targetLanguage.isoCode ?? "en"
                                        let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
                                        store.tts.speak(text: card.term, language: lang)
                                    }
                                    WordwayTurtleSlowButton(compact: true) {
                                        let iso = store.uiState.activeTrack?.targetLanguage.isoCode ?? "en"
                                        let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
                                        store.tts.speak(text: card.term, language: lang, slow: true)
                                    }
                                    WordwayPrimaryButton(
                                        text: isRecordingPronunciation ? "Dừng đọc" : "Đọc thử",
                                        icon: .mic,
                                        tone: isRecordingPronunciation ? .burntOrange : .tangerine,
                                        compact: true
                                    ) {
                                        handlePronunciationCapture(cardId: card.id)
                                    }
                                }
                            }

                            if let msg = pronunciationMessage {
                                WordwayNoticeBanner(text: msg)
                            }
                        }
                    }

                    if revealed {
                        HStack(spacing: 12) {
                            WordwaySecondaryButton(
                                text: "Quên — Ôn lại",
                                icon: .refresh,
                                lipColor: WordwayColors.dangerPrimary,
                                borderColor: WordwayColors.dangerPrimary.opacity(0.65),
                                inkColor: WordwayColors.dangerInk
                            ) {
                                _ = store.viewModel.recordRecall(
                                    cardId: card.id,
                                    source: RecallSource.review,
                                    passed: false
                                )
                                revealed = false
                                pronunciationMessage = nil
                            }

                            WordwayPrimaryButton(text: "Nhớ rồi", icon: .check, tone: .success) {
                                _ = store.viewModel.recordRecall(
                                    cardId: card.id,
                                    source: RecallSource.review,
                                    passed: true
                                )
                                revealed = false
                                pronunciationMessage = nil
                            }
                        }
                    }
                } else {
                    WordwayCard(
                        cornerRadius: 26,
                        padding: 24,
                        background: WordwayColors.heroPeachBg,
                        borderColor: WordwayColors.borderTonal,
                        showBottomLip: true,
                        lipColor: WordwayColors.blobPeach
                    ) {
                        VStack(spacing: 10) {
                            WordwayMascotView(pose: .book, height: 116, animated: true, showShadow: true, showSparkles: true)
                            Text("Bạn đã ôn xong thẻ hôm nay!").font(WordwayFonts.headlineSmall)
                            Text("Chụp thêm đồ vật bằng camera hoặc chơi minigame để giữ nhịp học nhé.")
                                .font(WordwayFonts.bodyMedium)
                                .foregroundColor(WordwayColors.inkSecondary)
                                .multilineTextAlignment(.center)
                            HStack(spacing: 10) {
                                WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                                WordwaySecondaryButton(text: "Chơi game", icon: .gamepad, compact: true, action: onOpenPlay)
                            }
                        }
                        .frame(maxWidth: .infinity)
                    }
                }
            }
            .padding(.horizontal, 16)
            .padding(.top, 8)
            .padding(.bottom, 116)
        }
        .background(WordwayColors.canvasCream)
        .onDisappear { audioRecorder.cancelAndRelease() }
    }
}

struct ProgressPlayTabView: View {
    @ObservedObject var store: WordwayStore
    @ObservedObject var audioRecorder: IosAudioRecorderAdapter
    var onImmersiveChanged: (Bool) -> Void = { _ in }
    @State private var pendingKind: MinigameKind?
    @State private var pendingUseDemo: Bool = false
    @State private var activeRound: MinigameRound?
    @State private var questionIndex: Int = 0
    @State private var comboCount: Int = 0
    @State private var celebrationNonce: Int = 0
    @State private var roundNotice: String?
    @State private var showHint: Bool = false
    @State private var revealedFlipIds: Set<String> = []
    @State private var showExitConfirm: Bool = false
    @State private var isRecordingSayWord: Bool = false

    private func triggerSayWordCapture(_ q: MinigameQuestion, isDemoRound: Bool) {
        if isRecordingSayWord {
            isRecordingSayWord = false
            let rec = audioRecorder.stopRecording()
            completeSayWordAttempt(q, audioUri: rec.audioUri, isDemoRound: isDemoRound)
            return
        }
        if audioRecorder.availability == .permissionRequired {
            audioRecorder.requestPermission { _ in
                Task { @MainActor in
                    beginSayWordCapture(q, isDemoRound: isDemoRound)
                }
            }
        } else {
            beginSayWordCapture(q, isDemoRound: isDemoRound)
        }
    }

    private func beginSayWordCapture(_ q: MinigameQuestion, isDemoRound: Bool) {
        let startedLive = audioRecorder.startRecording()
        isRecordingSayWord = true
        let waitSeconds = startedLive ? 2.0 : 0.65
        DispatchQueue.main.asyncAfter(deadline: .now() + waitSeconds) {
            if isRecordingSayWord {
                isRecordingSayWord = false
                let rec = startedLive ? audioRecorder.stopRecording() : nil
                completeSayWordAttempt(q, audioUri: rec?.audioUri, isDemoRound: isDemoRound)
            }
        }
    }

    private func completeSayWordAttempt(_ q: MinigameQuestion, audioUri: String?, isDemoRound: Bool) {
        if isDemoRound {
            submitAnswer(q, correct: true)
            return
        }
        Task {
            let fb = await store.evaluateCardPronunciation(
                cardId: q.targetCardId,
                audioUri: audioUri ?? "file:///tmp/say_the_word.wav"
            )
            if let bandFb = fb as? PronunciationFeedbackBandEvaluated {
                let passed = bandFb.band == Band.good || bandFb.band == Band.close
                submitAnswer(q, correct: passed)
            } else {
                submitAnswer(q, correct: true)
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
        case .listenAndPick: return .headphones
        case .sayTheWord: return .mic
        case .objectHunt: return .camera
        case .letterScramble, .fillInTheBlank: return .book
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
            return (WordwayColors.lavenderSoft, WordwayColors.lavenderInk.opacity(0.25), Color(hex: 0xE0D7FF), WordwayColors.lavenderInk, .sparkle)
        case .fillInTheBlank:
            return (Color(hex: 0xF1F8E9), WordwayColors.meadowMid.opacity(0.5), WordwayColors.blobSage, WordwayColors.pamGoodInk, .scenarios)
        case .objectHunt:
            return (Color(hex: 0xFFF0E8), WordwayColors.borderTonal, WordwayColors.blobPeach, WordwayColors.actionOrangePrimary, .camera)
        default:
            return (WordwayColors.heroPeachBg, WordwayColors.borderTonal, WordwayColors.blobPeach, WordwayColors.actionOrangePrimary, .gamepad)
        }
    }

    private func speakTerm(_ term: String) {
        let iso = store.uiState.activeTrack?.targetLanguage.isoCode ?? "en"
        let lang = LanguageCode.companion.fromIsoCode(isoCode: iso)
        store.tts.speak(text: term, language: lang)
    }

    private func submitAnswer(_ q: MinigameQuestion, correct: Bool) {
        _ = store.viewModel.submitMinigameAnswer(question: q, correct: correct)
        comboCount = correct ? comboCount + 1 : 0
        if correct { celebrationNonce += 1 }
        showHint = false
        revealedFlipIds = []
        roundNotice = correct ? "Chính xác!" : "Đáp án đúng: \(q.targetTerm)"
        questionIndex += 1
    }

    var body: some View {
        if let kindToLoad = pendingKind {
            WordwayLoadingScreen(
                pose: gamePose(kindToLoad),
                subtitle: "Play • Learn • Grow",
                statusText: "Đang chuẩn bị \(cleanTitle(kindToLoad))...",
                durationSeconds: 0.86,
                allowTapSkip: true,
                showFloatingLetters: kindToLoad == .listenAndPick,
                showViewfinderBrackets: kindToLoad == .objectHunt
            ) {
                if kindToLoad == .arcadeBlitz {
                    activeRound = store.startArcadeBlitzRound(maxQuestions: 16)
                } else {
                    activeRound = pendingUseDemo
                        ? store.viewModel.startDemoMinigameRound(kind: kindToLoad, maxQuestions: 4)
                        : store.viewModel.startMinigameRound(kind: kindToLoad, maxQuestions: 5)
                }
                questionIndex = 0
                comboCount = 0
                showHint = false
                revealedFlipIds = []
                roundNotice = nil
                pendingKind = nil
                onImmersiveChanged(true)
            }
            .onAppear { onImmersiveChanged(true) }
        } else if showExitConfirm, activeRound != nil {
            WordwayExitGameOverlay(
                onStay: { showExitConfirm = false },
                onExit: {
                    showExitConfirm = false
                    activeRound = nil
                    comboCount = 0
                    showHint = false
                    onImmersiveChanged(false)
                }
            )
        } else {
            let availability = store.viewModel.minigameAvailability(
                osOfflineAsrAvailable: true,
                remainingCloudAsks: nil
            )
            let dailyPoints = Int(store.viewModel.minigameDailyPoints())

            ZStack {
                WordwayColors.sunlitCream.ignoresSafeArea()
                WordwaySceneryBackdrop(
                    showMeadowHills: activeRound != nil,
                    showCornerBlobs: true,
                    showSparkles: true
                )

                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if let round = activeRound {
                            if round.kind == .arcadeBlitz {
                                ArcadeBlitzPlayView(
                                    initialRound: round,
                                    initialBestScore: Int(store.uiState.activeTrack?.arcadeBestScore ?? 0),
                                    onLoadNextBatch: { store.startArcadeBlitzRound(maxQuestions: 16) },
                                    onSpeakTerm: { term in speakTerm(term) },
                                    onSubmitAnswer: { q, correct in
                                        _ = store.viewModel.submitMinigameAnswer(question: q, correct: correct)
                                    },
                                    onRecordFinalScore: { finalScore in
                                        store.recordArcadeBlitzScore(finalScore)
                                    },
                                    onCelebration: { celebrationNonce += 1 },
                                    onRequestExit: { isFinished in
                                        if isFinished {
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
                                    if questionIndex >= round.questions.count {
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
                                    text: round.isDemoRound ? "Thẻ mẫu" : "\(dailyPoints)",
                                    icon: .star,
                                    background: WordwayColors.sunGoldSoft,
                                    foreground: WordwayColors.inkWarmBrown,
                                    borderColor: WordwayColors.sunGold
                                )
                            }

                            if let notice = roundNotice {
                                WordwayNoticeBanner(text: notice)
                            }

                            if questionIndex < round.questions.count {
                                let q = round.questions[questionIndex]

                                if q.kind == MinigameKind.listenAndPick {
                                    VStack(spacing: 14) {
                                        HStack(spacing: 12) {
                                            Spacer().frame(width: 54)
                                            WordwayPulsingOrb(glyph: .speaker, orbSize: 86) {
                                                speakTerm(q.targetTerm)
                                            }
                                            WordwayTurtleSlowButton { speakTerm(q.targetTerm) }
                                        }
                                        LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                                            ForEach(q.choices, id: \.cardId) { choice in
                                                Button {
                                                    submitAnswer(q, correct: choice.cardId == q.targetCardId)
                                                } label: {
                                                    VStack(spacing: 6) {
                                                        WordwayPhotoVisual(photoUri: choice.photoUri, label: choice.sense, height: 84, cornerRadius: 12)
                                                        Text(choice.sense).font(WordwayFonts.titleSmall).foregroundColor(WordwayColors.inkPrimary)
                                                    }
                                                    .padding(12)
                                                    .background(WordwayColors.surfaceElevated)
                                                    .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                                    .overlay(RoundedRectangle(cornerRadius: 20, style: .continuous).stroke(WordwayColors.borderTonal, lineWidth: 1.5))
                                                    .background(RoundedRectangle(cornerRadius: 20, style: .continuous).fill(WordwayColors.blobPeach).offset(y: 4))
                                                    .padding(.bottom, 4)
                                                }
                                                .buttonStyle(.plain)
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
                                        if isRecordingSayWord {
                                            WordwayPillTag(
                                                text: "Đang ghi âm giọng đọc...",
                                                icon: .mic,
                                                background: WordwayColors.heroPeachBg,
                                                foreground: WordwayColors.actionOrangePrimary,
                                                borderColor: WordwayColors.brandTangerine
                                            )
                                        }
                                        HStack(spacing: 18) {
                                            WordwayTurtleSlowButton(compact: true) { speakTerm(q.targetTerm) }
                                            WordwayPulsingOrb(glyph: .mic, orbSize: 86) {
                                                triggerSayWordCapture(q, isDemoRound: round.isDemoRound)
                                            }
                                            .scaleEffect(isRecordingSayWord ? (1.0 + CGFloat(audioRecorder.normalizedLevel) * 0.14) : 1.0)
                                            WordwayTonalChip(text: "Bỏ qua", unselectedBg: WordwayColors.sunGoldSoft) {
                                                audioRecorder.cancelAndRelease()
                                                isRecordingSayWord = false
                                                comboCount = 0
                                                questionIndex += 1
                                            }
                                        }
                                    }
                                } else if q.kind == MinigameKind.objectHunt {
                                    VStack(spacing: 14) {
                                        Button { speakTerm(q.targetTerm) } label: {
                                            HStack(spacing: 10) {
                                                WordwayIcon(glyph: .speaker, tint: WordwayColors.inkWarmBrown, size: 20)
                                                Text("Tìm: \(q.targetTerm.uppercased())")
                                                    .font(WordwayFonts.titleSmall)
                                                    .foregroundColor(WordwayColors.inkWarmBrown)
                                            }
                                            .frame(maxWidth: .infinity)
                                            .padding(.vertical, 11)
                                            .background(WordwayColors.brandTangerine)
                                            .clipShape(Capsule())
                                            .overlay(Capsule().stroke(WordwayColors.surfaceElevated, lineWidth: 2))
                                        }
                                        .buttonStyle(.plain)

                                        VStack(spacing: 10) {
                                            WordwayMascotView(pose: .camera, height: 88, animated: true, showShadow: false)
                                            Text(showHint ? "Gợi ý: \(q.targetSense)" : "Hướng camera vào vật thật khớp với từ trên")
                                                .font(WordwayFonts.bodySmall)
                                                .foregroundColor(WordwayColors.inkOnDark)
                                            HStack {
                                                WordwayTonalChip(text: "Gợi ý", icon: .hint, unselectedBg: WordwayColors.sunGoldSoft) { showHint.toggle() }
                                                Spacer()
                                                WordwayTonalChip(text: "Đổi từ", icon: .refresh, unselectedBg: WordwayColors.sunGoldSoft) { questionIndex += 1 }
                                            }
                                        }
                                        .frame(maxWidth: .infinity)
                                        .padding(18)
                                        .background(WordwayColors.cameraDark)
                                        .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))

                                        HStack(spacing: 10) {
                                            WordwayPrimaryButton(text: "Đã tìm thấy", icon: .check, tone: .success, compact: true) { submitAnswer(q, correct: true) }
                                            WordwaySecondaryButton(text: "Chưa thấy", compact: true) { submitAnswer(q, correct: false) }
                                        }
                                    }
                                } else if !q.choices.isEmpty {
                                    let isFlip = q.kind == MinigameKind.memoryFlip
                                    Text(q.promptText).font(WordwayFonts.titleMedium)
                                    LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                                        ForEach(Array(q.choices.enumerated()), id: \.element.cardId) { idx, choice in
                                            let isUp = !isFlip || revealedFlipIds.contains(choice.cardId) || showHint
                                            if !isUp {
                                                WordwayOrangeCardBack(winkingVariant: idx) {
                                                    revealedFlipIds.insert(choice.cardId)
                                                }
                                                .frame(height: 128)
                                            } else {
                                                Button {
                                                    submitAnswer(q, correct: choice.cardId == q.targetCardId)
                                                } label: {
                                                    VStack(spacing: 6) {
                                                        Text(choice.term).font(WordwayFonts.titleMedium).foregroundColor(WordwayColors.inkPrimary)
                                                        Text(choice.sense).font(WordwayFonts.labelChip).foregroundColor(WordwayColors.inkSecondary).lineLimit(1)
                                                    }
                                                    .frame(maxWidth: .infinity)
                                                    .frame(height: 124)
                                                    .background(WordwayColors.surfaceElevated)
                                                    .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
                                                    .overlay(RoundedRectangle(cornerRadius: 18, style: .continuous).stroke(WordwayColors.borderTonal, lineWidth: 2))
                                                    .background(RoundedRectangle(cornerRadius: 18, style: .continuous).fill(WordwayColors.blobPeach).offset(y: 4))
                                                    .padding(.bottom, 4)
                                                }
                                                .buttonStyle(.plain)
                                            }
                                        }
                                    }
                                    HStack(spacing: 10) {
                                        Text(comboCount >= 2 ? "Combo x\(comboCount)!" : "Chạm thẻ để ghép cặp đúng")
                                            .font(WordwayFonts.titleSmall)
                                            .monospacedDigit()
                                            .foregroundColor(comboCount >= 2 ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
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
                                        ) { showHint.toggle() }
                                    }
                                } else {
                                    Text(q.promptText).font(WordwayFonts.titleMedium)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(text: "Trả lời đúng", icon: .check, tone: .success, compact: true) { submitAnswer(q, correct: true) }
                                        WordwaySecondaryButton(text: "Cần ôn thêm", compact: true) { submitAnswer(q, correct: false) }
                                    }
                                }
                            } else {
                                WordwayCard(cornerRadius: 28, padding: 24, background: WordwayColors.heroPeachBg, borderColor: WordwayColors.borderTonal, showBottomLip: true, lipColor: WordwayColors.blobPeach) {
                                    VStack(spacing: 12) {
                                        WordwayMascotView(pose: gamePose(round.kind), height: 148, animated: true, showShadow: true, showSparkles: true)
                                        Text("Xuất sắc! Hoàn thành \(cleanTitle(round.kind))").font(WordwayFonts.headlineSmall).multilineTextAlignment(.center)
                                        WordwayPrimaryButton(text: "Quay lại danh sách trò chơi", icon: .check, tone: .success) {
                                            activeRound = nil
                                            comboCount = 0
                                            onImmersiveChanged(false)
                                        }
                                    }
                                    .frame(maxWidth: .infinity)
                                }
                            }
                            }
                        } else {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    WordwayWordmark(fontSize: 26, showRays: true, showOrangeEmblem: true)
                                    Text("Chơi ngắn 2 phút · Ôn từ bằng ảnh thật")
                                        .font(WordwayFonts.labelChip)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }
                                Spacer()
                                WordwayPillTag(
                                    text: "\(dailyPoints)/\(MinigameRound.companion.DAILY_POINTS_CAP)",
                                    icon: .star,
                                    background: WordwayColors.sunGoldSoft,
                                    foreground: WordwayColors.inkWarmBrown,
                                    borderColor: WordwayColors.sunGold
                                )
                            }

                            ArcadeBlitzHeroCard(
                                bestScore: Int(store.uiState.activeTrack?.arcadeBestScore ?? 0),
                                savedCardCount: Int(store.uiState.savedCardCount)
                            ) {
                                pendingUseDemo = false
                                pendingKind = .arcadeBlitz
                            }

                            let classicGames = availability.filter { $0.kind != .arcadeBlitz }
                            HStack {
                                Text("Trò chơi ôn từ khác (\(classicGames.count))")
                                    .font(WordwayFonts.titleMedium)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                Spacer()
                                Text("Chơi thử được ngay")
                                    .font(WordwayFonts.labelChip)
                                    .foregroundColor(WordwayColors.inkSecondary)
                            }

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
                                        WordwayPrimaryButton(text: "Chơi ngay", icon: .gamepad, tone: .tangerine, compact: true) {
                                            pendingUseDemo = false
                                            pendingKind = entry.kind
                                        }
                                    } else if entry.canTryWithDemoCards {
                                        WordwayPrimaryButton(text: "Chơi thử bằng thẻ mẫu", icon: .sparkle, tone: .tangerine, compact: true) {
                                            pendingUseDemo = true
                                            pendingKind = entry.kind
                                        }
                                    }
                                }
                            }
                        }
                    }
                    .padding(.horizontal, 16)
                    .padding(.top, 16)
                    .padding(.bottom, 122)
                }

                WordwayCelebrationBurst(triggerKey: celebrationNonce)
            }
            .onDisappear { audioRecorder.cancelAndRelease() }
        }
    }
}

struct PacksSettingsTabView: View {
    @ObservedObject var store: WordwayStore
    var onBack: () -> Void = {}
    @State private var showCloudConsentDialog: Bool = false
    @State private var benchmarkingPackId: String? = nil
    @State private var benchmarkNotice: String? = nil

    private func triggerBenchmark(packId: String) {
        guard benchmarkingPackId == nil else { return }
        benchmarkingPackId = packId
        benchmarkNotice = nil
        Task {
            let metrics = await store.runModelBenchmark(packId: packId)
            benchmarkingPackId = nil
            if let metrics {
                let statusVi = metrics.passedLatencyThreshold(
                    maxAcceptableTtftMs: DeviceTierThresholds.companion.DEFAULT.maxAcceptableBenchmarkLatencyMs
                ) ? "đạt chuẩn ngoại tuyến" : "nên bật AI đám mây khi cần nhanh"
                benchmarkNotice = String(
                    format: "Đo xong: TTFT %lld ms · %.1f tok/s (%@).",
                    metrics.ttftMs,
                    metrics.decodeTokensPerSec,
                    statusVi
                )
            } else {
                benchmarkNotice = "Chưa thể đo Benchmark — đảm bảo mô hình lõi đã tải hoàn chỉnh trên thiết bị."
            }
        }
    }

    var body: some View {
        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: false, showCornerBlobs: true, showSparkles: true)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    HStack {
                        WordwayTonalChip(text: "Quay lại", icon: .back, action: onBack)
                        Spacer()
                        WordwayWordmark(fontSize: 22, showRays: true)
                        Spacer()
                        WordwayPillTag(
                            text: "Cài đặt",
                            background: WordwayColors.actionGreenSoft,
                            foreground: WordwayColors.pamGoodInk,
                            borderColor: nil
                        )
                    }

                    WordwayCard(cornerRadius: 20, padding: 16) {
                        let rec = store.uiState.recommendedProcessingMode == ProcessingMode.offline ? "Ngoại tuyến" : "AI đám mây"
                        Text("Thiết bị nhóm \(store.uiState.deviceTier?.name ?? "Chưa đo") · Đề xuất \(rec)")
                            .font(WordwayFonts.titleMedium)
                        if let assessment = store.uiState.deviceAssessment {
                            Text("RAM \(assessment.capabilities.totalRamMb) MB · Khả dụng \(assessment.capabilities.availableMemoryMb) MB")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkSecondary)
                        }
                        if let lastBench = store.uiState.learner.lastBenchmark {
                            let passed = lastBench.passedLatencyThreshold(
                                maxAcceptableTtftMs: DeviceTierThresholds.companion.DEFAULT.maxAcceptableBenchmarkLatencyMs
                            )
                            WordwayDivider()
                            HStack {
                                Text("Kết quả Benchmark thực tế")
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
                                    WordwayPillTag(text: String(format: "Decode %.1f tok/s", lastBench.decodeTokensPerSec), background: WordwayColors.canvasCream, foreground: WordwayColors.inkPrimary)
                                    WordwayPillTag(text: String(format: "Prefill %.1f tok/s", lastBench.prefillTokensPerSec), background: WordwayColors.canvasCream, foreground: WordwayColors.inkPrimary)
                                    WordwayPillTag(text: "RAM ~\(lastBench.ramUsedMb) MB", background: WordwayColors.canvasCream, foreground: WordwayColors.inkSecondary)
                                }
                            }
                        }
                        if let notice = benchmarkNotice {
                            WordwayNoticeBanner(text: notice)
                        }
                        if let activeCore = store.viewModel.activeCoreModelPackDescriptor() {
                            WordwaySecondaryButton(
                                text: benchmarkingPackId != nil
                                    ? "Đang đo hiệu năng LiteRT-LM..."
                                    : "Chạy Benchmark (\(activeCore.displayName))",
                                icon: .sparkle,
                                compact: true,
                                enabled: benchmarkingPackId == nil
                            ) {
                                triggerBenchmark(packId: activeCore.id)
                            }
                        }
                    }

                    WordwayCard(cornerRadius: 20, padding: 16) {
                        Text("Chế độ xử lý AI").font(WordwayFonts.titleMedium)
                        HStack(spacing: 8) {
                            WordwayTonalChip(
                                text: "Ngoại tuyến (trên máy)",
                                selected: store.uiState.processingMode == ProcessingMode.offline,
                                selectedBg: WordwayColors.actionGreenSoft,
                                selectedInk: WordwayColors.pamGoodInk
                            ) {
                                store.viewModel.selectProcessingMode(mode: ProcessingMode.offline)
                            }
                            WordwayTonalChip(
                                text: "AI đám mây",
                                selected: store.uiState.processingMode == ProcessingMode.cloud
                            ) {
                                if store.uiState.isCloudConsentActive {
                                    store.viewModel.selectProcessingMode(mode: ProcessingMode.cloud)
                                } else {
                                    showCloudConsentDialog = true
                                }
                            }
                        }
                    }

                    ModelPackSettingsSectionView(
                        store: store,
                        downloader: store.modelPackDownloader,
                        benchmarkingPackId: benchmarkingPackId,
                        onRunBenchmark: { packId in triggerBenchmark(packId: packId) }
                    )
                }
                .padding(16)
            }

            if showCloudConsentDialog {
                WordwayDialogOverlay(
                    title: "Bật xử lý AI đám mây?",
                    message: "Ảnh đã nén và câu hỏi được gửi tạm tới máy chủ Wordway để trả lời nhanh hơn, không lưu lại lịch sử ảnh của bạn.",
                    confirmText: "Đồng ý bật",
                    confirmTone: .burntOrange,
                    dismissText: "Giữ ngoại tuyến",
                    badgeIcon: .sparkle,
                    headerTint: WordwayColors.heroPeachBg,
                    highlightNote: "Ảnh xóa ngay sau khi xử lý · Có thể đổi lại bất kỳ lúc nào",
                    onConfirm: {
                        store.viewModel.recordConsent(
                            type: ConsentType.cloudProcessing,
                            decision: ConsentDecision.granted,
                            policyVersion: WordwayCore.companion.DEFAULT_CONSENT_POLICY_VERSION
                        )
                        store.viewModel.selectProcessingMode(mode: ProcessingMode.cloud)
                        showCloudConsentDialog = false
                    },
                    onDismiss: { showCloudConsentDialog = false }
                )
            }
        }
    }
}

private struct ModelPackSettingsSectionView: View {
    @ObservedObject var store: WordwayStore
    @ObservedObject var downloader: IosModelPackDownloader
    var benchmarkingPackId: String? = nil
    var onRunBenchmark: (String) -> Void = { _ in }

    private func packTierVi(_ tier: ModelPackTier) -> String {
        switch tier {
        case .coreOffline: return "Gói lõi ngoại tuyến"
        case .targetLanguage: return "Gói ngôn ngữ"
        case .pronunciationPam: return "Gói chấm phát âm"
        default: return "Gói học"
        }
    }

    private func formatMb(_ bytes: Int64) -> String {
        String(format: "%.1f", Double(max(0, bytes)) / (1024.0 * 1024.0))
    }

    private func formatSpeed(_ bytesPerSecond: Int64) -> String {
        if bytesPerSecond <= 0 {
            return "Đang kết nối..."
        }
        if bytesPerSecond >= 1024 * 1024 {
            return String(format: "%.1f MB/s", Double(bytesPerSecond) / (1024.0 * 1024.0))
        }
        return String(format: "%.0f KB/s", Double(bytesPerSecond) / 1024.0)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            WordwayCard(cornerRadius: 20, padding: 16) {
                HStack {
                    Text("Cho phép tải gói model qua 4G/5G")
                        .font(WordwayFonts.bodyMedium)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Spacer()
                    WordwayToggle(isOn: $downloader.allowCellularDownload)
                }
            }

            Text("Gói học ngoại tuyến").font(WordwayFonts.titleLarge)

            ForEach(store.uiState.modelPackCatalog, id: \.descriptor.id) { entry in
            let desc = entry.descriptor
            let sizeMb = desc.sizeBytes / (1024 * 1024)
            let metrics = downloader.metricsByPackId[desc.id]
            let isVerifying = metrics?.isVerifying ?? false
            let isInstalled = entry.status == ModelPackStatus.installed
            let isDownloading = entry.status == ModelPackStatus.downloading || isVerifying
            let isPaused = entry.status == ModelPackStatus.paused
            let isFailed = entry.status == ModelPackStatus.failed

            let totalBytes = (metrics?.totalBytes ?? 0) > 0 ? (metrics?.totalBytes ?? desc.sizeBytes) : desc.sizeBytes
            let downloadedBytes: Int64 = {
                if entry.status == ModelPackStatus.downloading, let m = metrics {
                    return m.downloadedBytes
                }
                if entry.status == ModelPackStatus.paused, entry.downloadedBytes > 0 {
                    return entry.downloadedBytes
                }
                if let m = metrics, m.downloadedBytes > 0 {
                    return m.downloadedBytes
                }
                return entry.downloadedBytes
            }()
            let progress = totalBytes > 0
                ? min(1.0, max(0.0, Double(downloadedBytes) / Double(totalBytes)))
                : Double(entry.progressFraction)
            let percent = min(100, max(0, Int((progress * 100.0).rounded())))

            let needsCustomMirror = desc.requiresCustomMirror
                && desc.resolveDownloadUrl(mirrorBaseUrl: downloader.mirrorBaseUrl) == nil
                && !isInstalled
            let noticeReason: String? = {
                if let reason = entry.lastErrorReason, !reason.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    return reason
                }
                if let err = metrics?.errorMessage, !err.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    return err
                }
                if needsCustomMirror {
                    return desc.customMirrorNoticeVi
                }
                return nil
            }()

            let statusVi: String = {
                if isInstalled { return "Đã cài · \(sizeMb) MB" }
                if isVerifying { return "Kiểm tra SHA-256" }
                if isDownloading { return "Đang tải" }
                if isPaused { return "Tạm dừng" }
                if isFailed { return "Lỗi tải" }
                return "Chưa tải"
            }()

            WordwayCard(cornerRadius: 20, padding: 16, showBottomLip: true) {
                HStack(alignment: .center, spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(desc.displayName).font(WordwayFonts.titleSmall)
                        Text("\(sizeMb) MB · \(packTierVi(desc.tier))")
                            .font(WordwayFonts.labelNav)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                        if desc.id == ModelPackCatalog.shared.CORE_OFFLINE_E4B_PACK_ID {
                            Text("Bản chất lượng cao · Khuyến nghị máy nhóm A (RAM ≥ 8 GB)")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.actionOrangeInk)
                        } else if desc.id == ModelPackCatalog.shared.CORE_OFFLINE_PACK_ID {
                            Text("Mặc định nhẹ & nhanh · Hỗ trợ Ảnh + Giọng nói + Văn bản")
                                .font(WordwayFonts.labelNav)
                                .foregroundColor(WordwayColors.pamGoodInk)
                        }
                    }
                    Spacer()
                    WordwayPillTag(
                        text: statusVi,
                        background: isInstalled
                            ? WordwayColors.actionGreenSoft
                            : (isFailed ? WordwayColors.dangerSoft : WordwayColors.surfaceTonal),
                        foreground: isInstalled
                            ? WordwayColors.pamGoodInk
                            : (isFailed ? WordwayColors.dangerInk : WordwayColors.actionOrangeInk),
                        borderColor: nil
                    )
                }

                if isDownloading {
                    WordwayProgressBar(
                        progress: progress,
                        fillColor: isVerifying ? WordwayColors.actionGreenPrimary : WordwayColors.brandTangerine
                    )
                    Text(
                        isVerifying
                            ? "Đang kiểm tra toàn vẹn SHA-256..."
                            : "\(percent)% · \(formatMb(downloadedBytes)) / \(formatMb(totalBytes)) MB · \(formatSpeed(metrics?.bytesPerSecond ?? 0))"
                    )
                    .font(WordwayFonts.labelChip)
                    .monospacedDigit()
                    .foregroundColor(isVerifying ? WordwayColors.pamGoodInk : WordwayColors.inkSecondary)
                } else if isPaused {
                    WordwayProgressBar(
                        progress: progress,
                        fillColor: WordwayColors.brandTangerine
                    )
                    Text("\(percent)% · Đã lưu \(formatMb(downloadedBytes)) / \(formatMb(totalBytes)) MB")
                        .font(WordwayFonts.labelChip)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkSecondary)
                }

                if let notice = noticeReason {
                    let isErrorNotice = isFailed || metrics?.errorMessage != nil
                    Text(notice)
                        .font(WordwayFonts.bodySmall)
                        .foregroundColor(isErrorNotice ? WordwayColors.dangerInk : WordwayColors.actionOrangeInk)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(isErrorNotice ? WordwayColors.dangerSoft : WordwayColors.surfaceTonal)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(
                                    isErrorNotice ? WordwayColors.dangerInk.opacity(0.25) : WordwayColors.borderTonal,
                                    lineWidth: 1
                                )
                        )
                }

                HStack(spacing: 10) {
                    if isDownloading {
                        WordwaySecondaryButton(text: "Tạm dừng", compact: true) {
                            downloader.pause(packId: desc.id, viewModel: store.viewModel)
                        }
                    } else if isPaused {
                        WordwayPrimaryButton(text: "Tiếp tục tải", tone: .tangerine, compact: true) {
                            downloader.startOrResume(
                                descriptor: desc,
                                viewModel: store.viewModel,
                                freeStorageBytes: store.freeStorageBytes()
                            )
                        }
                        WordwayGhostButton(text: "Hủy & xóa tạm", isDanger: true) {
                            downloader.removePack(descriptor: desc, viewModel: store.viewModel)
                        }
                    } else if isInstalled {
                        VStack(alignment: .leading, spacing: 8) {
                            if desc.tier == ModelPackTier.coreOffline {
                                HStack(spacing: 8) {
                                    let activeCoreId = store.viewModel.activeCoreModelPackDescriptor()?.id
                                    if activeCoreId == desc.id {
                                        WordwayPillTag(
                                            text: "Đang dùng",
                                            icon: .check,
                                            background: WordwayColors.actionGreenSoft,
                                            foreground: WordwayColors.pamGoodInk,
                                            borderColor: WordwayColors.actionGreenPrimary
                                        )
                                    } else {
                                        WordwayPrimaryButton(text: "Kích hoạt", tone: .success, compact: true) {
                                            store.selectActiveCorePack(packId: desc.id)
                                        }
                                    }
                                    WordwaySecondaryButton(
                                        text: benchmarkingPackId == desc.id ? "Đang đo..." : "Benchmark",
                                        compact: true,
                                        enabled: benchmarkingPackId == nil
                                    ) {
                                        onRunBenchmark(desc.id)
                                    }
                                }
                            }
                            WordwayGhostButton(text: "Gỡ gói", icon: .trash, isDanger: true) {
                                downloader.removePack(descriptor: desc, viewModel: store.viewModel)
                            }
                        }
                    } else {
                        let ctaLabel = isFailed
                            ? "Thử tải lại"
                            : (downloader.allowCellularDownload ? "Tải xuống" : "Tải qua Wi-Fi")
                        WordwayPrimaryButton(text: ctaLabel, tone: .tangerine, compact: true) {
                            downloader.startOrResume(
                                descriptor: desc,
                                viewModel: store.viewModel,
                                freeStorageBytes: store.freeStorageBytes()
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

struct MomentsTabView: View {
    @ObservedObject var store: WordwayStore
    var onOpenCamera: () -> Void = {}
    var onOpenPlay: () -> Void = {}
    @State private var section: MomentsSection = .circle
    @State private var provider: MomentAuthProvider = .emailOtp
    @State private var displayName: String = "Minh"
    @State private var providerToken: String = "minh@wordway.app"
    @State private var dateOfBirth: String = "2003-05-15"
    @State private var attested16Plus: Bool = false
    @State private var inviteCodeInput: String = ""
    @State private var selectedCardId: String?
    @State private var selectedFriendId: String?
    @State private var selectedTtl: DirectMomentTtl = .days7
    @State private var applyPrivacyBlur: Bool = true
    @State private var publishToDiscover: Bool = false

    var body: some View {
        let account = store.uiState.momentsAccount
        let eligibleCards = store.viewModel.momentEligibleCards(publicOnly: publishToDiscover)

        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: false, showCornerBlobs: true, showSparkles: true)
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    WordwayWordmark(fontSize: 26, showRays: true)
                    Text("Gửi thẻ từ vựng tới bạn thân (tối đa 20 bạn) · Không bình luận · Không nhắn tin")
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(WordwayColors.inkSecondary)

                    if let notice = store.statusNotice {
                        WordwayNoticeBanner(text: notice)
                    }

                    if account.ageGateLockedUnder16 {
                        WordwayCard(
                            cornerRadius: 26,
                            padding: 22,
                            background: WordwayColors.heroPeachBg,
                            borderColor: WordwayColors.borderTonal,
                            showBottomLip: true,
                            lipColor: WordwayColors.blobPeach
                        ) {
                            VStack(spacing: 12) {
                                WordwayMascotView(pose: .book, height: 116, animated: true, showShadow: true, showSparkles: true)
                                WordwayPillTag(
                                    text: "Bảo vệ người học dưới 16 tuổi",
                                    background: WordwayColors.dangerSoft,
                                    foreground: WordwayColors.dangerInk,
                                    borderColor: WordwayColors.dangerInk.opacity(0.25)
                                )
                                Text("Moments dành cho người học từ 16 tuổi trở lên")
                                    .font(WordwayFonts.titleLarge)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .multilineTextAlignment(.center)
                                Text("Bạn vẫn dùng đầy đủ Camera Hỏi đáp, Bộ sưu tập, Ôn tập và Minigames ngoại tuyến mà không cần tài khoản.")
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                    .multilineTextAlignment(.center)
                                HStack(spacing: 10) {
                                    WordwayPrimaryButton(text: "Mở camera", icon: .camera, tone: .burntOrange, compact: true, action: onOpenCamera)
                                    WordwayPrimaryButton(text: "Chơi game", icon: .gamepad, tone: .tangerine, compact: true, action: onOpenPlay)
                                }
                            }
                            .frame(maxWidth: .infinity)
                        }
                    } else if !account.isSignedIn {
                        WordwayCard(cornerRadius: 24, padding: 20, showBottomLip: true) {
                            HStack(spacing: 12) {
                                WordwayMascotView(pose: .cards, height: 70, animated: true, showShadow: false)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Bật Moments tùy chọn (16+)").font(WordwayFonts.titleLarge)
                                    Text("Gửi thẻ từ vựng lên widget bạn thân và khám phá Discover.")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }
                            }
                            HStack(spacing: 8) {
                                WordwayTonalChip(text: "Email OTP", selected: provider == .emailOtp) { provider = .emailOtp }
                                WordwayTonalChip(text: "Google", selected: provider == .google) { provider = .google }
                                WordwayTonalChip(text: "Apple", selected: provider == .apple) { provider = .apple }
                            }
                            WordwayTextField(label: "Tên hiển thị", text: $displayName)
                            WordwayTextField(label: "Email hoặc mã xác thực", text: $providerToken)
                            WordwayTextField(label: "Ngày sinh (YYYY-MM-DD)", text: $dateOfBirth)
                            WordwayCheckboxRow(label: "Tôi xác nhận mình từ đủ 16 tuổi trở lên.", checked: $attested16Plus)
                            let canActivateMoments =
                                attested16Plus &&
                                !displayName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                                !providerToken.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                                !dateOfBirth.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            if !attested16Plus {
                                Text("Hãy đánh dấu ô xác nhận đủ 16 tuổi ở trên để bật Moments.")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                            }
                            WordwayPrimaryButton(
                                text: "Bật Wordway Moments",
                                tone: .burntOrange,
                                enabled: canActivateMoments
                            ) {
                                store.createMomentsAccount(
                                    provider: provider,
                                    providerToken: providerToken,
                                    displayName: displayName,
                                    dateOfBirth: dateOfBirth,
                                    ageAttested16Plus: attested16Plus
                                )
                            }
                        }
                    } else {
                        WordwaySegmentedBar(
                            options: MomentsSection.allCases.map { $0.rawValue },
                            selectedIndex: section == .circle ? 0 : 1,
                            onSelectIndex: { idx in section = idx == 0 ? .circle : .discover }
                        )

                        if section == .circle {
                            WordwayCard(cornerRadius: 20, padding: 16, showBottomLip: true) {
                                HStack {
                                    Text(account.displayName ?? "Hồ sơ Moments").font(WordwayFonts.titleLarge)
                                    Spacer()
                                    WordwayPillTag(
                                        text: "Vòng bạn \(account.circleCount)/\(account.circleLimit)",
                                        background: WordwayColors.actionGreenSoft,
                                        foreground: WordwayColors.pamGoodInk,
                                        borderColor: nil
                                    )
                                }
                                HStack(spacing: 10) {
                                    WordwayPrimaryButton(text: "Tạo mã mời", icon: .plus, tone: .tangerine, compact: true) {
                                        store.createFriendInvite()
                                    }
                                    WordwaySecondaryButton(text: "Đồng bộ", icon: .refresh, compact: true) {
                                        store.refreshMoments()
                                    }
                                }
                                if let code = store.latestInviteCode {
                                    WordwayNoticeBanner(text: "Mã mời hiện tại: \(code)")
                                }
                                HStack(alignment: .bottom, spacing: 8) {
                                    WordwayTextField(label: "Nhập mã mời bạn", placeholder: "Nhập mã...", text: $inviteCodeInput)
                                    WordwayPrimaryButton(text: "Kết bạn", tone: .success, compact: true) {
                                        store.acceptFriendInvite(code: inviteCodeInput)
                                        inviteCodeInput = ""
                                    }
                                    .frame(width: 108)
                                }
                                ForEach(store.uiState.circleFriends, id: \.accountId) { friend in
                                    HStack {
                                        Text(friend.displayName).font(WordwayFonts.titleSmall)
                                        Spacer()
                                        WordwayGhostButton(text: "Hủy bạn", isDanger: true) {
                                            store.removeCircleFriend(accountId: friend.accountId)
                                        }
                                    }
                                }
                            }

                            if !store.uiState.pendingMomentSends.isEmpty {
                                WordwayNoticeBanner(
                                    text: "\(store.uiState.pendingMomentSends.count) khoảnh khắc sẽ tự gửi khi có mạng",
                                    actionLabel: "Thử lại",
                                    onAction: { store.retryPendingMoments() }
                                )
                            }

                            WordwayCard(cornerRadius: 20, padding: 16) {
                                Text("Gửi thẻ qua Moments").font(WordwayFonts.titleLarge)
                                HStack(spacing: 8) {
                                    WordwayTonalChip(text: "Bạn thân (Widget)", selected: !publishToDiscover) {
                                        publishToDiscover = false
                                    }
                                    WordwayTonalChip(text: "Công khai Discover", selected: publishToDiscover) {
                                        publishToDiscover = true
                                        applyPrivacyBlur = true
                                    }
                                }
                                if publishToDiscover {
                                    Text("Chỉ thẻ chụp bằng camera mới đăng lên Discover. Ảnh luôn được làm mờ khuôn mặt và biển số.")
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                }
                                ScrollView(.horizontal, showsIndicators: false) {
                                    HStack(spacing: 8) {
                                        ForEach(eligibleCards.prefix(8), id: \.id) { card in
                                            let activeId = selectedCardId ?? eligibleCards.first?.id
                                            WordwayTonalChip(text: card.term, selected: activeId == card.id) {
                                                selectedCardId = card.id
                                            }
                                        }
                                    }
                                }
                                if !publishToDiscover {
                                    ScrollView(.horizontal, showsIndicators: false) {
                                        HStack(spacing: 8) {
                                            ForEach(store.uiState.circleFriends, id: \.accountId) { friend in
                                                let activeFriend = selectedFriendId ?? store.uiState.circleFriends.first?.accountId
                                                WordwayTonalChip(text: friend.displayName, selected: activeFriend == friend.accountId) {
                                                    selectedFriendId = friend.accountId
                                                }
                                            }
                                        }
                                    }
                                    HStack(spacing: 8) {
                                        WordwayTonalChip(text: "24h", selected: selectedTtl == .hours24) { selectedTtl = .hours24 }
                                        WordwayTonalChip(text: "7 ngày", selected: selectedTtl == .days7) { selectedTtl = .days7 }
                                        WordwayTonalChip(text: "30 ngày", selected: selectedTtl == .days30) { selectedTtl = .days30 }
                                    }
                                    HStack {
                                        Text("Làm mờ khuôn mặt & biển số").font(WordwayFonts.bodySmall)
                                        Spacer()
                                        WordwayToggle(isOn: $applyPrivacyBlur)
                                    }
                                }
                                WordwayPrimaryButton(
                                    text: store.isProcessingPrivacyBlur
                                        ? "Đang làm mờ khuôn mặt & biển số..."
                                        : (publishToDiscover ? "Đăng lên Discover" : "Gửi bạn ngay"),
                                    icon: .share,
                                    tone: .success,
                                    enabled: !store.isProcessingPrivacyBlur
                                        && !eligibleCards.isEmpty
                                        && (publishToDiscover || !store.uiState.circleFriends.isEmpty)
                                ) {
                                    if let cId = selectedCardId ?? eligibleCards.first?.id {
                                        if publishToDiscover {
                                            store.publishPublicMoment(cardId: cId)
                                        } else if let fId = selectedFriendId ?? store.uiState.circleFriends.first?.accountId {
                                            store.sendDirectMoment(
                                                cardId: cId,
                                                recipientIds: [fId],
                                                ttl: selectedTtl,
                                                applyBlur: applyPrivacyBlur
                                            )
                                        }
                                    }
                                }
                            }

                            Text("Thẻ đã nhận (\(store.uiState.inboxMoments.count))").font(WordwayFonts.titleLarge)

                            ForEach(store.uiState.inboxMoments, id: \.momentId) { moment in
                                WordwayCard(cornerRadius: 20, padding: 16, showBottomLip: true) {
                                    HStack {
                                        Text(moment.term).font(WordwayFonts.headlineSmall)
                                        Spacer()
                                        WordwayPillTag(
                                            text: "\(moment.senderDisplayName) · \(moment.targetLanguage.isoCode.uppercased())",
                                            background: WordwayColors.actionGreenSoft,
                                            foreground: WordwayColors.pamGoodInk,
                                            borderColor: nil
                                        )
                                    }
                                    Text("\(moment.sense) · \(moment.phonetic)")
                                        .font(WordwayFonts.bodyMedium)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                    HStack(spacing: 10) {
                                        WordwayPrimaryButton(
                                            text: moment.savedLocally ? "Đã lưu" : "Lưu về bộ thẻ",
                                            icon: .check,
                                            tone: .success,
                                            compact: true,
                                            enabled: !moment.savedLocally
                                        ) {
                                            store.saveReceivedMoment(momentId: moment.momentId)
                                        }
                                        WordwaySecondaryButton(text: "Nghe", icon: .speaker, compact: true) {
                                            let lang = LanguageCode.companion.fromIsoCode(isoCode: moment.targetLanguage.isoCode)
                                            store.tts.speak(text: moment.term, language: lang)
                                        }
                                        .frame(width: 108)
                                    }
                                    HStack {
                                        WordwayGhostButton(text: "Báo cáo", icon: .flag) {
                                            store.reportMoment(momentId: moment.momentId)
                                        }
                                        if let senderId = moment.senderAccountId {
                                            WordwayGhostButton(text: "Chặn", isDanger: true) {
                                                store.blockSender(accountId: senderId, displayName: moment.senderDisplayName)
                                            }
                                        }
                                    }
                                }
                            }

                            if !store.sentMoments.isEmpty {
                                Text("Thẻ đã gửi (\(store.sentMoments.count))").font(WordwayFonts.titleLarge)
                                ForEach(store.sentMoments, id: \.moment.momentId) { sent in
                                    WordwayCard(cornerRadius: 18, padding: 14) {
                                        HStack {
                                            VStack(alignment: .leading, spacing: 2) {
                                                Text(sent.moment.term).font(WordwayFonts.titleMedium)
                                                Text("\(sent.saveCount) lượt lưu")
                                                    .font(WordwayFonts.labelNav)
                                                    .monospacedDigit()
                                                    .foregroundColor(WordwayColors.inkSecondary)
                                            }
                                            Spacer()
                                            WordwayGhostButton(text: "Thu hồi", isDanger: true) {
                                                store.withdrawMoment(momentId: sent.moment.momentId)
                                            }
                                        }
                                    }
                                }
                            }

                            Button {
                                store.deleteMomentsAccount()
                            } label: {
                                Text("Xóa hồ sơ Moments")
                                    .font(WordwayFonts.labelButton)
                                    .foregroundColor(WordwayColors.dangerInk)
                                    .frame(maxWidth: .infinity)
                                    .padding(.vertical, 14)
                                    .background(WordwayColors.dangerSoft)
                                    .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 16, style: .continuous)
                                            .stroke(WordwayColors.dangerInk.opacity(0.25), lineWidth: 1.5)
                                    )
                            }
                            .buttonStyle(.plain)
                        } else {
                            WordwayCard(cornerRadius: 20, padding: 16) {
                                HStack {
                                    Text("Discover cộng đồng").font(WordwayFonts.titleLarge)
                                    Spacer()
                                    WordwayToggle(
                                        isOn: Binding(
                                            get: { account.discoverEnabled },
                                            set: { store.setDiscoverEnabled($0) }
                                        )
                                    )
                                }
                                Text("Tắt mặc định. Bộ thẻ luôn ở trên máy bạn — chỉ hỗ trợ Lưu và Báo cáo.")
                                    .font(WordwayFonts.bodySmall)
                                    .foregroundColor(WordwayColors.inkSecondary)
                                if account.discoverEnabled {
                                    WordwaySecondaryButton(text: "Làm mới Discover", icon: .refresh, compact: true) {
                                        store.refreshDiscoverFeed()
                                    }
                                }
                            }

                            if account.discoverEnabled {
                                if let topItem = store.uiState.discoverFeed.first {
                                    DiscoverCardStackView(
                                        item: topItem,
                                        remainingCount: store.uiState.discoverFeed.count,
                                        onSpeak: {
                                            let lang = LanguageCode.companion.fromIsoCode(isoCode: topItem.targetLanguage.isoCode)
                                            store.tts.speak(text: topItem.term, language: lang)
                                        },
                                        onSave: { store.saveDiscoverMoment(momentId: topItem.momentId) },
                                        onNext: { store.markDiscoverSeen(momentId: topItem.momentId) },
                                        onReport: { store.reportDiscoverMoment(momentId: topItem.momentId) }
                                    )
                                } else {
                                    WordwayNoticeBanner(
                                        text: store.uiState.discoverExhaustedNoticeVi
                                            ?? "Chưa có thẻ mới trong Discover — hãy bấm làm mới nhé."
                                    )
                                }
                            }
                        }
                    }
                }
                .padding(.horizontal, 16)
                .padding(.top, 16)
                .padding(.bottom, 116)
            }
            .background(WordwayColors.canvasCream)

            if let missingId = store.missingTrackMomentId {
                WordwayDialogOverlay(
                    title: "Thêm ngôn ngữ \(store.missingTrackLanguage?.isoCode.uppercased() ?? "")?",
                    message: "Thẻ này thuộc ngôn ngữ \(store.missingTrackLanguage?.isoCode.uppercased() ?? "") mà bạn chưa bật học. Wordway sẽ tạo bộ thẻ riêng và lưu thẻ ngay.",
                    confirmText: "Thêm & lưu",
                    confirmTone: .success,
                    dismissText: "Để sau",
                    badgePose: .book,
                    headerTint: WordwayColors.heroMintBg,
                    onConfirm: { store.saveReceivedMoment(momentId: missingId, createMissingTrack: true) },
                    onDismiss: { store.missingTrackMomentId = nil }
                )
            }
        }
    }
}

private struct DiscoverCardStackView: View {
    let item: DiscoverMoment
    let remainingCount: Int
    let onSpeak: () -> Void
    let onSave: () -> Void
    let onNext: () -> Void
    let onReport: () -> Void

    var body: some View {
        let sourceBadge = item.isOfficialSeed ? "Từ Wordway" : item.senderDisplayName
        VStack(spacing: 14) {
            ZStack(alignment: .top) {
                if remainingCount >= 3 {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(WordwayColors.stackPeekBack)
                        .overlay(
                            RoundedRectangle(cornerRadius: 28, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .frame(height: 340)
                        .padding(.horizontal, 24)
                        .padding(.top, 22)
                }
                if remainingCount >= 2 {
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .fill(WordwayColors.stackPeekMid)
                        .overlay(
                            RoundedRectangle(cornerRadius: 28, style: .continuous)
                                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                        )
                        .frame(height: 340)
                        .padding(.horizontal, 12)
                        .padding(.top, 11)
                }

                ZStack {
                    WordwayPhotoVisual(
                        photoUri: item.photoUrl,
                        label: item.topic,
                        height: 340,
                        cornerRadius: 28,
                        background: WordwayColors.surfaceTonal,
                        withBottomScrim: true
                    )

                    VStack {
                        HStack {
                            Text("\(sourceBadge) · \(item.topic)")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkOnDark)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                            Spacer()
                            Text("\(item.difficulty.name) · Còn \(remainingCount)")
                                .font(WordwayFonts.labelChip)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkOnDark)
                                .padding(.horizontal, 12)
                                .padding(.vertical, 7)
                                .background(WordwayColors.cameraGlass)
                                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                        }
                        Spacer()
                        HStack(alignment: .bottom) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.term)
                                    .font(WordwayFonts.headlineLarge)
                                    .foregroundColor(WordwayColors.inkOnDark)
                                Text("\(item.sense) · \(item.phonetic)")
                                    .font(WordwayFonts.bodyMedium)
                                    .foregroundColor(WordwayColors.inkOnDark.opacity(0.9))
                            }
                            Spacer()
                            Button(action: onSpeak) {
                                WordwayIcon(glyph: .speaker, tint: WordwayColors.inkOnDark, size: 20)
                                    .frame(width: 44, height: 44)
                                    .background(WordwayColors.cameraGlass)
                                    .clipShape(Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(16)
                }
                .frame(height: 340)
                .overlay(
                    RoundedRectangle(cornerRadius: 28, style: .continuous)
                        .stroke(WordwayColors.borderCrisp, lineWidth: 2)
                )
            }

            HStack(spacing: 10) {
                WordwayPrimaryButton(text: "Lưu về bộ thẻ", icon: .check, tone: .success, action: onSave)
                WordwaySecondaryButton(text: "Thẻ tiếp", icon: .forward, action: onNext)
                    .frame(width: 132)
            }
            WordwayGhostButton(text: "Báo cáo nội dung không phù hợp", icon: .flag, isDanger: true, action: onReport)
        }
    }
}
