import SwiftUI
import WordwayShared

/// Pinned hero card at the top of the Play tab launching the 60-second Arcade Blitz minigame.
struct ArcadeBlitzHeroCard: View {
    let bestScore: Int
    let savedCardCount: Int
    var onStartArcade: () -> Void

    var body: some View {
        WordwayCard(
            cornerRadius: 26,
            padding: 18,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.actionOrangePrimary,
            showBottomLip: true,
            lipColor: WordwayColors.brandTangerineLip
        ) {
            HStack(spacing: 12) {
                WordwayMascotView(pose: .arcade, height: 80, animated: false, showShadow: false)
                VStack(alignment: .leading, spacing: 5) {
                    HStack(spacing: 6) {
                        WordwayPillTag(
                            text: "60s · 3 tim",
                            icon: .heart,
                            background: WordwayColors.dangerSoft,
                            foreground: WordwayColors.dangerInk,
                            borderColor: nil
                        )
                        WordwayPillTag(
                            text: "Kỷ lục: \(bestScore)",
                            icon: .star,
                            background: WordwayColors.sunGoldSoft,
                            foreground: WordwayColors.inkWarmBrown,
                            borderColor: WordwayColors.sunGold
                        )
                    }
                    Text("Phản xạ 60s")
                        .font(WordwayFonts.headlineSmall)
                        .foregroundColor(WordwayColors.inkPrimary)
                    Text(
                        savedCardCount > 0
                            ? "Nhìn ảnh vật thể quanh bạn và chọn đúng từ trước khi hết 60 giây."
                            : "Chơi ngay với bộ từ khởi động trong 60 giây."
                    )
                    .font(WordwayFonts.bodySmall)
                    .foregroundColor(WordwayColors.inkSecondary)
                }
            }
            WordwayPrimaryButton(
                text: "Bắt đầu Phản xạ 60s",
                icon: .gamepad,
                tone: .burntOrange,
                action: onStartArcade
            )
        }
    }
}

/// Immersive 60-second Arcade Blitz gameplay view matching Android `ArcadeBlitzPlayStage`.
/// Delegates all scoring, streak multiplier, and countdown formatting rules to KMP `WordwayCore`.
struct ArcadeBlitzPlayView: View {
    let initialRound: MinigameRound
    let initialBestScore: Int
    var onLoadNextBatch: () -> MinigameRound
    var onSpeakTerm: (String) -> Void
    var onSubmitAnswer: (MinigameQuestion, Bool) -> Void
    var onStepArcade: (ArcadeBlitzState, String, Bool) -> ArcadeBlitzStepResult
    var onRecordFinalScore: (Int32) -> Void
    var onCelebration: () -> Void
    var onRequestExit: (Bool) -> Void

    @State private var round: MinigameRound
    @State private var questionIndex: Int = 0
    @State private var remainingSeconds: Int = Int(ArcadeBlitzState.companion.DEFAULT_DURATION_SECONDS)
    @State private var blitzState: ArcadeBlitzState = Self.freshBlitzState()
    @State private var isMuted: Bool = false
    @State private var selectedChoiceId: String? = nil
    @State private var isLocked: Bool = false
    @State private var hasRecordedFinal: Bool = false
    @State private var sessionNonce: Int = 0
    @State private var advanceTask: Task<Void, Never>? = nil

    private static func freshBlitzState() -> ArcadeBlitzState {
        ArcadeBlitzState(
            score: 0,
            streak: 0,
            maxStreak: 0,
            heartsRemaining: ArcadeBlitzState.companion.DEFAULT_HEARTS,
            correctCount: 0,
            totalAnswered: 0,
            uniqueCorrectCardIds: Set<String>()
        )
    }

    init(
        initialRound: MinigameRound,
        initialBestScore: Int,
        onLoadNextBatch: @escaping () -> MinigameRound,
        onSpeakTerm: @escaping (String) -> Void,
        onSubmitAnswer: @escaping (MinigameQuestion, Bool) -> Void,
        onStepArcade: @escaping (ArcadeBlitzState, String, Bool) -> ArcadeBlitzStepResult,
        onRecordFinalScore: @escaping (Int32) -> Void,
        onCelebration: @escaping () -> Void,
        onRequestExit: @escaping (Bool) -> Void
    ) {
        self.initialRound = initialRound
        self.initialBestScore = initialBestScore
        self.onLoadNextBatch = onLoadNextBatch
        self.onSpeakTerm = onSpeakTerm
        self.onSubmitAnswer = onSubmitAnswer
        self.onStepArcade = onStepArcade
        self.onRecordFinalScore = onRecordFinalScore
        self.onCelebration = onCelebration
        self.onRequestExit = onRequestExit
        _round = State(initialValue: initialRound)
    }

    private var isFinished: Bool { remainingSeconds <= 0 || blitzState.isGameOver }
    private var hearts: Int { Int(blitzState.heartsRemaining) }
    private var score: Int { Int(blitzState.score) }
    private var maxStreak: Int { Int(blitzState.maxStreak) }
    private var multiplier: Int { Int(blitzState.currentMultiplier) }
    private var uniqueCorrectCount: Int { blitzState.uniqueCorrectCardIds.count }
    private var liveBest: Int { max(initialBestScore, score) }
    private var currentQuestion: MinigameQuestion? {
        questionIndex < round.questions.count ? round.questions[questionIndex] : nil
    }
    private var timerTaskId: String { "\(sessionNonce)-\(isFinished)" }

    private func recordFinalIfNeeded() {
        if isFinished && !hasRecordedFinal {
            hasRecordedFinal = true
            onRecordFinalScore(blitzState.score)
        }
    }

    private func restartArcade() {
        advanceTask?.cancel()
        advanceTask = nil
        round = onLoadNextBatch()
        questionIndex = 0
        remainingSeconds = Int(ArcadeBlitzState.companion.DEFAULT_DURATION_SECONDS)
        blitzState = Self.freshBlitzState()
        selectedChoiceId = nil
        isLocked = false
        hasRecordedFinal = false
        sessionNonce += 1
    }

    private func handleChoiceTap(_ q: MinigameQuestion, choiceId: String) {
        guard !isLocked && !isFinished else { return }
        isLocked = true
        selectedChoiceId = choiceId
        let isCorrect = choiceId == q.targetCardId
        onSubmitAnswer(q, isCorrect)

        let step = onStepArcade(blitzState, q.targetCardId, isCorrect)
        blitzState = step.state

        if step.correct {
            onCelebration()
            if !isMuted {
                onSpeakTerm(q.targetTerm)
            }
        }

        if isFinished {
            recordFinalIfNeeded()
        }

        advanceTask?.cancel()
        advanceTask = Task {
            try? await Task.sleep(for: .milliseconds(360))
            guard !Task.isCancelled else { return }
            selectedChoiceId = nil
            isLocked = false
            if !isFinished {
                if questionIndex + 1 < round.questions.count {
                    questionIndex += 1
                } else {
                    round = onLoadNextBatch()
                    questionIndex = 0
                }
            }
        }
    }

    var body: some View {
        let maxHearts = Int(ArcadeBlitzState.companion.DEFAULT_HEARTS)

        VStack(spacing: 12) {
            // 1. Arcade Top HUD
            HStack {
                WordwayIconButton(
                    glyph: .close,
                    size: 44,
                    cornerRadius: 22,
                    faceColor: WordwayColors.surfaceTonal,
                    borderColor: WordwayColors.borderTonal,
                    lipColor: WordwayColors.blobPeach,
                    accessibilityLabelText: "Thoát"
                ) {
                    advanceTask?.cancel()
                    onRequestExit(isFinished)
                }

                Spacer()

                let urgent = remainingSeconds <= 10 && !isFinished
                Text(MinigameRules.shared.formatCountdown(secondsRemaining: Int32(remainingSeconds)))
                    .font(WordwayFonts.titleLarge)
                    .monospacedDigit()
                    .foregroundColor(urgent ? WordwayColors.dangerInk : WordwayColors.inkPrimary)
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                    .background(urgent ? WordwayColors.dangerSoft : WordwayColors.surfaceElevated)
                    .clipShape(Capsule())
                    .overlay(
                        Capsule().stroke(
                            urgent ? WordwayColors.dangerInk : WordwayColors.actionOrangePrimary,
                            lineWidth: 2
                        )
                    )

                Spacer()

                HStack(spacing: 4) {
                    ForEach(0..<maxHearts, id: \.self) { idx in
                        WordwayIcon(
                            glyph: .heart,
                            tint: idx < hearts ? WordwayColors.dangerInk : WordwayColors.borderCrisp,
                            size: 21,
                            filled: idx < hearts,
                            strokeWidth: 2.4
                        )
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Còn \(hearts) trên \(maxHearts) tim")

                Spacer()

                WordwayIconButton(
                    glyph: .speaker,
                    size: 44,
                    cornerRadius: 22,
                    faceColor: isMuted ? WordwayColors.surfaceMuted : WordwayColors.actionGreenSoft,
                    borderColor: isMuted ? WordwayColors.borderCrisp : WordwayColors.actionGreenPrimary,
                    lipColor: isMuted ? WordwayColors.lipNeutral : WordwayColors.blobSage,
                    tint: isMuted ? WordwayColors.inkTertiary : WordwayColors.pamGoodInk,
                    accessibilityLabelText: isMuted ? "Bật âm thanh" : "Tắt âm thanh"
                ) {
                    isMuted.toggle()
                }
            }

            // 2. Scoreboard Strip
            HStack(spacing: 8) {
                arcadeStatCell(label: "Điểm", value: "\(score)", accent: WordwayColors.actionOrangePrimary)
                arcadeStatCell(label: "Từ đúng", value: "\(uniqueCorrectCount)", accent: WordwayColors.actionGreenPrimary)
                arcadeStatCell(label: "Kỷ lục", value: "\(liveBest)", accent: WordwayColors.inkWarmBrown)
                arcadeStatCell(label: "Chuỗi", value: "\(multiplier)x", accent: multiplier >= 2 ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
            }

            if isFinished {
                let beatRecord = score > initialBestScore && score > 0
                WordwayCard(
                    cornerRadius: 28,
                    padding: 22,
                    background: WordwayColors.heroPeachBg,
                    borderColor: WordwayColors.borderTonal,
                    showBottomLip: true,
                    lipColor: WordwayColors.blobPeach
                ) {
                    VStack(spacing: 12) {
                        WordwayMascotView(
                            pose: score > 0 ? .celebrate : .waveBye,
                            height: 136,
                            animated: true,
                            showShadow: true,
                            showSparkles: false
                        )
                        if beatRecord {
                            WordwayPillTag(
                                text: "Kỷ lục mới!",
                                icon: .star,
                                background: WordwayColors.sunGoldSoft,
                                foreground: WordwayColors.inkWarmBrown,
                                borderColor: WordwayColors.sunGold
                            )
                        }
                        Text(hearts == 0 ? "Hết 3 tim rồi!" : "Hết giờ 60 giây!")
                            .font(WordwayFonts.headlineSmall)
                            .multilineTextAlignment(.center)
                        Text("Bạn đạt \(score) điểm · \(uniqueCorrectCount) từ chính xác · Chuỗi dài nhất \(maxStreak).")
                            .font(WordwayFonts.bodyMedium)
                            .monospacedDigit()
                            .foregroundColor(WordwayColors.inkSecondary)
                            .multilineTextAlignment(.center)
                        WordwayPrimaryButton(text: "Chơi lại 60s", icon: .refresh, tone: .burntOrange) {
                            restartArcade()
                        }
                        WordwaySecondaryButton(text: "Về danh sách trò chơi", compact: true) {
                            advanceTask?.cancel()
                            onRequestExit(true)
                        }
                    }
                    .frame(maxWidth: .infinity)
                }
            } else if let q = currentQuestion {
                // 3. Object Spotlight Card
                WordwayCard(
                    cornerRadius: 26,
                    padding: 18,
                    background: WordwayColors.surfaceElevated,
                    borderColor: WordwayColors.borderTonal,
                    showBottomLip: true,
                    lipColor: WordwayColors.blobPeach
                ) {
                    VStack(spacing: 10) {
                        HStack {
                            WordwayPillTag(
                                text: q.isDemoRound ? "Từ mẫu" : "Thẻ của bạn",
                                background: q.isDemoRound ? WordwayColors.surfaceTonal : WordwayColors.actionGreenSoft,
                                foreground: q.isDemoRound ? WordwayColors.actionOrangeInk : WordwayColors.pamGoodInk,
                                borderColor: nil
                            )
                            Spacer()
                            Text("Vật này gọi là gì?")
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.inkSecondary)
                        }

                        ZStack(alignment: .bottomTrailing) {
                            WordwayPhotoVisual(
                                photoUri: q.photoUri,
                                label: q.targetSense,
                                height: 156,
                                cornerRadius: 78,
                                background: WordwayColors.heroPeachBg
                            )
                            .frame(width: 156, height: 156)
                            .clipShape(Circle())
                            .overlay(Circle().stroke(WordwayColors.brandTangerine, lineWidth: 3.5))

                            WordwayMascotView(pose: .arcade, height: 42, animated: false, showShadow: false)
                                .frame(width: 54, height: 54)
                                .background(WordwayColors.sunlitCream)
                                .clipShape(Circle())
                                .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 2))
                        }

                        Text(q.targetSense)
                            .font(WordwayFonts.titleMedium)
                            .foregroundColor(WordwayColors.inkWarmBrown)
                            .multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                }

                // 4. 2x2 Tactile Answer Grid
                LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 12) {
                    ForEach(Array(q.choices.prefix(4)), id: \.cardId) { choice in
                        let isSelected = selectedChoiceId == choice.cardId
                        let isCorrectChoice = choice.cardId == q.targetCardId
                        let showCorrect = selectedChoiceId != nil && isCorrectChoice
                        let showWrong = isSelected && !isCorrectChoice

                        let face: Color = showCorrect
                            ? WordwayColors.actionGreenPrimary
                            : (showWrong ? WordwayColors.dangerInk : WordwayColors.surfaceElevated)
                        let lip: Color = showCorrect
                            ? WordwayColors.actionGreenLip
                            : (showWrong ? WordwayColors.pamRetryInk : WordwayColors.blobPeach)
                        let border: Color = showCorrect
                            ? WordwayColors.actionGreenPrimary
                            : (showWrong ? WordwayColors.dangerInk : WordwayColors.borderTonal)
                        let ink: Color = (showCorrect || showWrong) ? WordwayColors.inkOnDark : WordwayColors.inkPrimary

                        Button {
                            WordwayHaptics.impact(.light)
                            handleChoiceTap(q, choiceId: choice.cardId)
                        } label: {
                            Text(choice.term)
                                .font(WordwayFonts.titleMedium)
                                .foregroundColor(ink)
                                .multilineTextAlignment(.center)
                                .lineLimit(2)
                                .padding(.horizontal, 10)
                                .frame(maxWidth: .infinity)
                                .frame(height: 78)
                                .background(face)
                                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                                .overlay(
                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                        .stroke(border, lineWidth: 2)
                                )
                                .background(
                                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                                        .fill(lip)
                                        .offset(y: 4)
                                )
                                .padding(.bottom, 4)
                        }
                        .buttonStyle(.plain)
                        .disabled(isLocked)
                    }
                }
            }
        }
        .task(id: timerTaskId) {
            guard !isFinished else {
                recordFinalIfNeeded()
                return
            }
            while !Task.isCancelled && !isFinished {
                try? await Task.sleep(for: .seconds(1))
                guard !Task.isCancelled, !isFinished else { break }
                if remainingSeconds > 0 {
                    remainingSeconds -= 1
                }
                if isFinished {
                    recordFinalIfNeeded()
                    break
                }
            }
        }
        .onChange(of: isFinished) { _, finished in
            if finished {
                recordFinalIfNeeded()
            }
        }
        .onDisappear {
            advanceTask?.cancel()
            advanceTask = nil
        }
    }

    @ViewBuilder
    private func arcadeStatCell(label: String, value: String, accent: Color) -> some View {
        VStack(spacing: 2) {
            Text(value)
                .font(WordwayFonts.titleMedium)
                .monospacedDigit()
                .foregroundColor(accent)
            Text(label)
                .font(WordwayFonts.labelNav)
                .foregroundColor(WordwayColors.inkSecondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 8)
        .background(WordwayColors.surfaceElevated)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }
}
