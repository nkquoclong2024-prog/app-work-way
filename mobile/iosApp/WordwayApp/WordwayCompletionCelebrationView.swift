import SwiftUI
import WordwayShared

/// Duolingo-inspired completion celebration screen for Review sessions and Minigame rounds
/// (Bé Cam CELEBRATION + animated fireworks + 3 colored-cap stat cards + fanfare + 3D CTA).
struct WordwayCompletionCelebrationView: View {
    var store: WordwayStore
    let summary: LearningSessionSummary
    var primaryButtonTitle: String = "Tiếp tục"
    var secondaryButtonTitle: String? = nil
    var onSecondaryAction: (() -> Void)? = nil
    var onContinue: () -> Void

    @State private var burstNonce: Int = 0
    @State private var didFireCelebration: Bool = false

    var body: some View {
        ZStack {
            WordwayColors.canvasCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: true, showCornerBlobs: true, showSparkles: true)

            VStack(spacing: 0) {
                ScrollView {
                    VStack(spacing: 18) {
                        Spacer().frame(height: 16)

                        WordwayMascotView(
                            pose: .celebrate,
                            height: 158,
                            animated: true,
                            showShadow: true,
                            showSparkles: true
                        )

                        if summary.streakDays > 0 {
                            WordwayPillTag(
                                text: "Chuỗi \(summary.streakDays) ngày học",
                                icon: .star,
                                background: WordwayColors.sunGoldSoft,
                                foreground: WordwayColors.inkWarmBrown,
                                borderColor: WordwayColors.sunGold
                            )
                        }

                        VStack(spacing: 6) {
                            Text(summary.headlineVi)
                                .font(WordwayFonts.headlineLarge)
                                .foregroundColor(WordwayColors.inkPrimary)
                                .multilineTextAlignment(.center)
                            Text(summary.subtitleVi)
                                .font(WordwayFonts.bodyMedium)
                                .monospacedDigit()
                                .foregroundColor(WordwayColors.inkSecondary)
                                .multilineTextAlignment(.center)
                        }
                        .padding(.horizontal, 8)

                        // 3 colored-cap stat cards (XP, Duration, Accuracy)
                        HStack(spacing: 10) {
                            CelebrationStatCard(
                                title: "Tổng XP",
                                value: "+\(summary.xpEarned)",
                                capColor: WordwayColors.brandTangerine,
                                lipColor: WordwayColors.brandTangerineLip,
                                valueColor: WordwayColors.actionOrangeInk,
                                capInkColor: WordwayColors.inkPrimary
                            )
                            CelebrationStatCard(
                                title: "Thời gian",
                                value: WordwayDisplayLabels.shared.formatSessionDuration(
                                    elapsedSeconds: summary.elapsedSeconds
                                ),
                                capColor: WordwayColors.accentBlueInk,
                                lipColor: WordwayColors.accentBlueLip,
                                valueColor: WordwayColors.accentBlueInk,
                                capInkColor: WordwayColors.inkOnDark
                            )
                            CelebrationStatCard(
                                title: "Chính xác",
                                value: "\(summary.accuracyPercent)%",
                                capColor: WordwayColors.actionGreenPrimary,
                                lipColor: WordwayColors.actionGreenLip,
                                valueColor: WordwayColors.pamGoodInk,
                                capInkColor: WordwayColors.inkOnDark
                            )
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.bottom, 24)
                }

                VStack(spacing: 10) {
                    WordwayDivider()
                    VStack(spacing: 10) {
                        WordwayPrimaryButton(
                            text: primaryButtonTitle,
                            icon: .check,
                            tone: .success,
                            action: onContinue
                        )
                        if let secondaryTitle = secondaryButtonTitle, let secondaryAction = onSecondaryAction {
                            WordwaySecondaryButton(
                                text: secondaryTitle,
                                icon: .refresh,
                                compact: true,
                                action: secondaryAction
                            )
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, 12)
                    .padding(.bottom, 20)
                }
                .background(WordwayColors.canvasCream)
            }

            WordwayCelebrationBurst(triggerKey: burstNonce)
        }
        .onAppear {
            guard !didFireCelebration else { return }
            didFireCelebration = true
            store.setBackgroundMusicActive(false)
            burstNonce += 1
            store.playSoundEffect(.lessonFanfare)
            WordwayHaptics.success(enabled: store.learnerState.learner.hapticsEnabled)
        }
    }
}

private struct CelebrationStatCard: View {
    let title: String
    let value: String
    let capColor: Color
    let lipColor: Color
    let valueColor: Color
    let capInkColor: Color

    var body: some View {
        VStack(spacing: 0) {
            Text(title)
                .font(WordwayFonts.labelNav)
                .foregroundColor(capInkColor)
                .lineLimit(1)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 7)
                .background(capColor)

            Text(value)
                .font(WordwayFonts.titleLarge)
                .monospacedDigit()
                .foregroundColor(valueColor)
                .lineLimit(1)
                .minimumScaleFactor(0.8)
                .frame(maxWidth: .infinity)
                .padding(.vertical, 14)
                .padding(.horizontal, 6)
                .background(WordwayColors.surfaceElevated)
        }
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(capColor, lineWidth: 2)
        )
        .background(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .fill(lipColor)
                .offset(y: 4)
        )
        .padding(.bottom, 4)
    }
}
