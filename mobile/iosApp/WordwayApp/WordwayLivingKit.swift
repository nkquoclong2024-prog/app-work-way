import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

enum WordwayMascotPose: String, CaseIterable {
    case cards = "mascot_cards"
    case headphones = "mascot_headphones"
    case mic = "mascot_mic"
    case camera = "mascot_camera"
    case book = "mascot_book"
    case arcade = "mascot_arcade"
    case celebrate = "mascot_celebrate"
    case friends = "mascot_friends"
    case explore = "mascot_explore"
    case thinking = "mascot_thinking"
    case waveBye = "mascot_wave_bye"
}

/// Loads bundled Figma Bé Cam transparent PNG from app bundle or Asset Catalog, with crisp vector fallback.
struct WordwayMascotView: View {
    let pose: WordwayMascotPose
    var height: CGFloat = 156
    var animated: Bool = true
    var showShadow: Bool = true
    var showSparkles: Bool = false

    @State private var isUp: Bool = false

    private func loadBundledImage() -> Image? {
        #if canImport(UIKit)
        if let path = Bundle.main.path(forResource: pose.rawValue, ofType: "png"),
           let uiImg = UIImage(contentsOfFile: path) {
            return Image(uiImage: uiImg)
        }
        if let uiImg = UIImage(named: pose.rawValue) {
            return Image(uiImage: uiImg)
        }
        #endif
        return nil
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            if showShadow {
                Ellipse()
                    .fill(WordwayColors.sunGold.opacity(0.24))
                    .frame(width: height * 0.92, height: 16)
                    .scaleEffect(isUp ? 0.84 : 1.0)
                    .padding(.bottom, 2)
            }

            if showSparkles {
                Canvas { ctx, size in
                    drawFourPointStar(
                        ctx: &ctx,
                        center: CGPoint(x: size.width * 0.10, y: size.height * 0.24),
                        radius: isUp ? 9 : 6,
                        color: WordwayColors.sunGold
                    )
                    drawFourPointStar(
                        ctx: &ctx,
                        center: CGPoint(x: size.width * 0.90, y: size.height * 0.20),
                        radius: isUp ? 5.5 : 8,
                        color: WordwayColors.brandTangerine
                    )
                    drawFourPointStar(
                        ctx: &ctx,
                        center: CGPoint(x: size.width * 0.86, y: size.height * 0.78),
                        radius: isUp ? 7 : 5,
                        color: WordwayColors.brandGreen
                    )
                }
                .frame(width: height * 1.45, height: height * 1.05)
            }

            Group {
                if let img = loadBundledImage() {
                    img
                        .resizable()
                        .scaledToFit()
                } else {
                    WordwayMascotBadge(size: height * 0.72)
                }
            }
            .frame(height: height)
            .padding(.bottom, showShadow ? 10 : 0)
            .offset(y: (animated && isUp) ? -8 : 0)
            .rotationEffect(.degrees(animated ? (isUp ? 1.6 : -1.6) : 0))
        }
        .onAppear {
            guard animated else { return }
            withAnimation(.easeInOut(duration: 1.5).repeatForever(autoreverses: true)) {
                isUp = true
            }
        }
    }
}

private func drawFourPointStar(ctx: inout GraphicsContext, center: CGPoint, radius: CGFloat, color: Color) {
    let inner = radius * 0.36
    var path = Path()
    path.move(to: CGPoint(x: center.x, y: center.y - radius))
    path.addQuadCurve(to: CGPoint(x: center.x + radius, y: center.y), control: CGPoint(x: center.x + inner, y: center.y - inner))
    path.addQuadCurve(to: CGPoint(x: center.x, y: center.y + radius), control: CGPoint(x: center.x + inner, y: center.y + inner))
    path.addQuadCurve(to: CGPoint(x: center.x - radius, y: center.y), control: CGPoint(x: center.x - inner, y: center.y + inner))
    path.addQuadCurve(to: CGPoint(x: center.x, y: center.y - radius), control: CGPoint(x: center.x - inner, y: center.y - inner))
    path.closeSubpath()
    ctx.fill(path, with: .color(color))
}

/// Storybook pastel scenery backdrop faithful to Figma `Trang trí nền` & `Phong cảnh đồi xanh`.
struct WordwaySceneryBackdrop: View {
    var showMeadowHills: Bool = false
    var showCornerBlobs: Bool = true
    var showSparkles: Bool = true

    @State private var pulse: Bool = false

    var body: some View {
        Canvas { ctx, size in
            let w = size.width
            let h = size.height

            if showCornerBlobs {
                var tl = Path()
                tl.move(to: .zero)
                tl.addLine(to: CGPoint(x: w * 0.34, y: 0))
                tl.addCurve(
                    to: CGPoint(x: 0, y: h * 0.13),
                    control1: CGPoint(x: w * 0.32, y: h * 0.08),
                    control2: CGPoint(x: w * 0.16, y: h * 0.11)
                )
                tl.closeSubpath()
                ctx.fill(tl, with: .color(WordwayColors.blobButter.opacity(0.85)))

                var tr = Path()
                tr.move(to: CGPoint(x: w * 0.72, y: 0))
                tr.addLine(to: CGPoint(x: w, y: 0))
                tr.addLine(to: CGPoint(x: w, y: h * 0.11))
                tr.addCurve(
                    to: CGPoint(x: w * 0.72, y: 0),
                    control1: CGPoint(x: w * 0.84, y: h * 0.09),
                    control2: CGPoint(x: w * 0.78, y: h * 0.04)
                )
                tr.closeSubpath()
                ctx.fill(tr, with: .color(WordwayColors.blobSage.opacity(0.65)))

                ctx.fill(
                    Path(ellipseIn: CGRect(x: w * 0.86, y: h * 0.34, width: w * 0.24, height: h * 0.10)),
                    with: .color(WordwayColors.blobPeach.opacity(0.45))
                )
                ctx.fill(
                    Path(ellipseIn: CGRect(x: -w * 0.10, y: h * 0.50, width: w * 0.20, height: h * 0.09)),
                    with: .color(WordwayColors.blobSage.opacity(0.45))
                )
            }

            if showSparkles {
                let r1: CGFloat = pulse ? 9.5 : 7.0
                let r2: CGFloat = pulse ? 6.5 : 9.0
                drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.10, y: h * 0.15), radius: r1, color: WordwayColors.sunGold.opacity(0.75))
                drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.89, y: h * 0.58), radius: r2, color: WordwayColors.sunGold.opacity(0.72))
                drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.08, y: h * 0.62), radius: r1 * 0.8, color: WordwayColors.sunGold.opacity(0.65))
            }

            if showMeadowHills {
                let hillTop = h * 0.83

                var backDune = Path()
                backDune.move(to: CGPoint(x: w * 0.42, y: h))
                backDune.addQuadCurve(
                    to: CGPoint(x: w, y: hillTop - 6),
                    control: CGPoint(x: w * 0.72, y: hillTop - 22)
                )
                backDune.addLine(to: CGPoint(x: w, y: h))
                backDune.closeSubpath()
                ctx.fill(backDune, with: .color(WordwayColors.blobButter))

                var midHill = Path()
                midHill.move(to: CGPoint(x: 0, y: hillTop + 18))
                midHill.addCurve(
                    to: CGPoint(x: w, y: hillTop + 10),
                    control1: CGPoint(x: w * 0.28, y: hillTop - 16),
                    control2: CGPoint(x: w * 0.68, y: hillTop + 4)
                )
                midHill.addLine(to: CGPoint(x: w, y: h))
                midHill.addLine(to: CGPoint(x: 0, y: h))
                midHill.closeSubpath()
                ctx.fill(midHill, with: .color(WordwayColors.meadowLight))

                var leftSwell = Path()
                leftSwell.move(to: CGPoint(x: 0, y: hillTop + 34))
                leftSwell.addQuadCurve(to: CGPoint(x: w * 0.48, y: h), control: CGPoint(x: w * 0.24, y: hillTop + 14))
                leftSwell.addLine(to: CGPoint(x: 0, y: h))
                leftSwell.closeSubpath()
                ctx.fill(leftSwell, with: .color(WordwayColors.meadowMid.opacity(0.85)))

                var rightSwell = Path()
                rightSwell.move(to: CGPoint(x: w * 0.52, y: h))
                rightSwell.addQuadCurve(to: CGPoint(x: w, y: hillTop + 26), control: CGPoint(x: w * 0.78, y: hillTop + 12))
                rightSwell.addLine(to: CGPoint(x: w, y: h))
                rightSwell.closeSubpath()
                ctx.fill(rightSwell, with: .color(WordwayColors.meadowDeep.opacity(0.72)))
            }
        }
        .ignoresSafeArea()
        .onAppear {
            withAnimation(.easeInOut(duration: 2.0).repeatForever(autoreverses: true)) {
                pulse = true
            }
        }
    }
}

/// Full-screen Figma `Play • Learn • Grow` splash & minigame loading experience.
struct WordwayLoadingScreen: View {
    let pose: WordwayMascotPose
    var subtitle: String = "Play • Learn • Grow"
    var statusText: String = "Đang chuẩn bị..."
    var durationSeconds: Double = 0.90
    var allowTapSkip: Bool = true
    var showFloatingLetters: Bool = false
    var showViewfinderBrackets: Bool = false
    let onFinished: () -> Void

    @State private var progress: Double = 0.08
    @State private var tileFloat: Bool = false
    @State private var completed: Bool = false

    private func finishOnce() {
        guard !completed else { return }
        completed = true
        onFinished()
    }

    var body: some View {
        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: true, showCornerBlobs: true, showSparkles: true)

            VStack(spacing: 0) {
                Spacer()

                WordwayWordmark(fontSize: 40, showRays: true)
                Text(subtitle)
                    .font(WordwayFonts.titleMedium)
                    .foregroundColor(WordwayColors.inkWarmBrown)
                    .padding(.top, 8)

                Canvas { ctx, size in
                    var p = Path()
                    p.move(to: CGPoint(x: 4, y: size.height * 0.78))
                    p.addQuadCurve(
                        to: CGPoint(x: size.width - 4, y: size.height * 0.72),
                        control: CGPoint(x: size.width * 0.5, y: size.height * 0.05)
                    )
                    ctx.stroke(p, with: .color(WordwayColors.sunGold.opacity(0.75)), style: StrokeStyle(lineWidth: 4, lineCap: .round))
                }
                .frame(width: 176, height: 14)

                ZStack {
                    if showViewfinderBrackets {
                        Canvas { ctx, size in
                            let arm: CGFloat = 28
                            var p = Path()
                            p.move(to: CGPoint(x: 0, y: arm)); p.addLine(to: .zero); p.addLine(to: CGPoint(x: arm, y: 0))
                            p.move(to: CGPoint(x: size.width - arm, y: 0)); p.addLine(to: CGPoint(x: size.width, y: 0)); p.addLine(to: CGPoint(x: size.width, y: arm))
                            p.move(to: CGPoint(x: 0, y: size.height - arm)); p.addLine(to: CGPoint(x: 0, y: size.height)); p.addLine(to: CGPoint(x: arm, y: size.height))
                            p.move(to: CGPoint(x: size.width - arm, y: size.height)); p.addLine(to: CGPoint(x: size.width, y: size.height)); p.addLine(to: CGPoint(x: size.width, y: size.height - arm))
                            ctx.stroke(p, with: .color(WordwayColors.sunGold.opacity(0.55)), style: StrokeStyle(lineWidth: 4.5, lineCap: .round))
                        }
                        .frame(width: 256, height: 200)
                    }

                    if showFloatingLetters {
                        HStack {
                            Text("A")
                                .font(WordwayFonts.headlineSmall)
                                .foregroundColor(WordwayColors.actionOrangePrimary)
                                .frame(width: 52, height: 52)
                                .background(WordwayColors.surfaceTonal)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.sunGold.opacity(0.65), lineWidth: 2))
                                .rotationEffect(.degrees(-12))
                                .offset(y: tileFloat ? -6 : 6)
                            Spacer()
                            Text("B")
                                .font(WordwayFonts.headlineSmall)
                                .foregroundColor(WordwayColors.actionGreenPrimary)
                                .frame(width: 52, height: 52)
                                .background(WordwayColors.surfaceTonal)
                                .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: 14, style: .continuous).stroke(WordwayColors.sunGold.opacity(0.65), lineWidth: 2))
                                .rotationEffect(.degrees(11))
                                .offset(y: tileFloat ? 6 : -6)
                        }
                        .padding(.horizontal, 12)
                    }

                    WordwayMascotView(
                        pose: pose,
                        height: pose == .cards ? 168 : 188,
                        animated: true,
                        showShadow: true
                    )
                }
                .frame(height: 220)
                .padding(.top, 26)

                Text(statusText)
                    .font(WordwayFonts.titleMedium)
                    .foregroundColor(WordwayColors.inkWarmBrown)
                    .padding(.top, 24)

                HStack(spacing: 12) {
                    WordwayProgressBar(progress: progress, fillColor: WordwayColors.brandTangerine, height: 20)
                    Text("\(Int(progress * 100))%")
                        .font(WordwayFonts.titleSmall)
                        .monospacedDigit()
                        .foregroundColor(WordwayColors.inkWarmBrown)
                        .frame(width: 46, alignment: .trailing)
                }
                .padding(.top, 12)

                if allowTapSkip {
                    Text("Chạm bất kỳ đâu để vào ngay")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkTertiary)
                        .padding(.top, 12)
                }

                Spacer()
                Spacer()
            }
            .padding(.horizontal, 28)
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if allowTapSkip { finishOnce() }
        }
        .task {
            withAnimation(.easeInOut(duration: 1.4).repeatForever(autoreverses: true)) {
                tileFloat = true
            }
            withAnimation(.easeInOut(duration: durationSeconds)) {
                progress = 1.0
            }
            try? await Task.sleep(nanoseconds: UInt64(durationSeconds * 1_000_000_000))
            finishOnce()
        }
    }
}

/// Full-screen sunlit hills `Thoát game?` overlay faithful to Figma `344:224`.
struct WordwayExitGameOverlay: View {
    let onStay: () -> Void
    let onExit: () -> Void

    var body: some View {
        ZStack {
            WordwayColors.sunlitCream.ignoresSafeArea()
            WordwaySceneryBackdrop(showMeadowHills: true, showCornerBlobs: true, showSparkles: true)

            VStack(spacing: 16) {
                WordwayWordmark(fontSize: 36, showRays: true)
                WordwayMascotView(pose: .waveBye, height: 122, animated: true, showShadow: true)
                Text("Thoát ván chơi?")
                    .font(WordwayFonts.headlineLarge)
                    .foregroundColor(WordwayColors.inkWarmBrown)
                Text("Các câu bạn đã trả lời vẫn được lưu vào lịch ôn tập.")
                    .font(WordwayFonts.bodyMedium)
                    .foregroundColor(WordwayColors.inkSecondary)
                    .multilineTextAlignment(.center)
                VStack(spacing: 12) {
                    WordwayPrimaryButton(text: "Không, chơi tiếp", tone: .success, action: onStay)
                    WordwayPrimaryButton(text: "Có, thoát ván", tone: .tangerine, action: onExit)
                }
                .padding(.top, 10)
            }
            .padding(.horizontal, 28)
        }
    }
}

/// Concentric pulsing tangerine orb (Speaker / Mic) from Figma `337:41` & `346:561`.
struct WordwayPulsingOrb: View {
    let glyph: WordwayIconGlyph
    var orbSize: CGFloat = 84
    var isPulsing: Bool = true
    let action: () -> Void

    @State private var expand: Bool = false

    var body: some View {
        Button {
            WordwayHaptics.impact(.medium)
            action()
        } label: {
            ZStack {
                Circle()
                    .fill(WordwayColors.surfaceWarmActive.opacity(0.65))
                    .frame(width: orbSize + 34, height: orbSize + 34)
                    .scaleEffect((isPulsing && expand) ? 1.14 : 0.96)
                Circle()
                    .fill(WordwayColors.brandTangerine.opacity(0.24))
                    .frame(width: orbSize + 16, height: orbSize + 16)
                    .scaleEffect((isPulsing && expand) ? 1.07 : 0.98)
                ZStack(alignment: .top) {
                    Circle()
                        .fill(WordwayColors.actionOrangePrimary)
                        .frame(width: orbSize, height: orbSize)
                        .offset(y: 4)
                    Circle()
                        .fill(
                            LinearGradient(
                                colors: [Color(hex: 0xFFA940), WordwayColors.brandTangerine],
                                startPoint: .top,
                                endPoint: .bottom
                            )
                        )
                        .frame(width: orbSize, height: orbSize)
                        .overlay(Circle().stroke(Color.white.opacity(0.45), lineWidth: 2))
                        .overlay(
                            WordwayIcon(
                                glyph: glyph,
                                tint: WordwayColors.inkWarmBrown,
                                size: orbSize * 0.44,
                                strokeWidth: 2.8
                            )
                        )
                }
                .frame(width: orbSize, height: orbSize + 4)
            }
            .frame(width: orbSize + 44, height: orbSize + 44)
        }
        .buttonStyle(.plain)
        .onAppear {
            guard isPulsing else { return }
            withAnimation(.easeInOut(duration: 1.15).repeatForever(autoreverses: true)) {
                expand = true
            }
        }
    }
}

/// Cute custom vector turtle `0.75x` slow-playback circular button (Figma `337:41`).
struct WordwayTurtleSlowButton: View {
    var compact: Bool = false
    let action: () -> Void

    var body: some View {
        let d: CGFloat = compact ? 54 : 64
        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            ZStack(alignment: .top) {
                Circle()
                    .fill(WordwayColors.borderTonal)
                    .frame(width: d, height: d)
                    .offset(y: 3)
                VStack(spacing: 1) {
                    Canvas { ctx, size in
                        let w = size.width
                        let h = size.height
                        let brown = WordwayColors.inkWarmBrown
                        var lines = Path()
                        lines.move(to: CGPoint(x: w * 0.04, y: h * 0.46))
                        lines.addLine(to: CGPoint(x: w * 0.16, y: h * 0.46))
                        lines.move(to: CGPoint(x: w * 0.08, y: h * 0.68))
                        lines.addLine(to: CGPoint(x: w * 0.18, y: h * 0.68))
                        ctx.stroke(lines, with: .color(brown), style: StrokeStyle(lineWidth: 1.6, lineCap: .round))

                        var shell = Path()
                        shell.move(to: CGPoint(x: w * 0.22, y: h * 0.70))
                        shell.addCurve(
                            to: CGPoint(x: w * 0.76, y: h * 0.70),
                            control1: CGPoint(x: w * 0.24, y: h * 0.12),
                            control2: CGPoint(x: w * 0.74, y: h * 0.12)
                        )
                        shell.closeSubpath()
                        ctx.fill(shell, with: .color(WordwayColors.meadowMid))
                        ctx.stroke(shell, with: .color(brown), style: StrokeStyle(lineWidth: 1.8, lineCap: .round, lineJoin: .round))

                        let headRect = CGRect(x: w * 0.74, y: h * 0.36, width: h * 0.36, height: h * 0.36)
                        ctx.fill(Path(ellipseIn: headRect), with: .color(WordwayColors.meadowLight))
                        ctx.stroke(Path(ellipseIn: headRect), with: .color(brown), lineWidth: 1.6)
                    }
                    .frame(width: 28, height: 18)

                    Text("0.75x")
                        .font(WordwayFonts.labelNav)
                        .foregroundColor(WordwayColors.inkWarmBrown)
                }
                .frame(width: d, height: d)
                .background(WordwayColors.surfaceTonal)
                .clipShape(Circle())
                .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1.5))
            }
            .frame(width: d, height: d + 3)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Đọc chậm 0.75x")
    }
}

/// Playful winking orange memory/match card back straight from Figma `330:39`.
struct WordwayOrangeCardBack: View {
    let winkingVariant: Int
    let action: () -> Void

    var body: some View {
        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            ZStack(alignment: .top) {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(WordwayColors.actionOrangePrimary)
                    .padding(.top, 4)
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(
                        LinearGradient(
                            colors: [Color(hex: 0xFFA83E), WordwayColors.brandTangerine],
                            startPoint: .top,
                            endPoint: .bottom
                        )
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 18, style: .continuous)
                            .stroke(Color(hex: 0xFFC170), lineWidth: 1.8)
                    )
                    .overlay(
                        Canvas { ctx, size in
                            let w = size.width
                            let h = size.height
                            let star = Color(hex: 0xFFC56E).opacity(0.55)
                            drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.16, y: h * 0.18), radius: 5.5, color: star)
                            drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.84, y: h * 0.20), radius: 4.5, color: star)
                            drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.18, y: h * 0.82), radius: 4.5, color: star)
                            drawFourPointStar(ctx: &ctx, center: CGPoint(x: w * 0.82, y: h * 0.80), radius: 5.5, color: star)

                            let cx = w * 0.5
                            let cy = h * 0.54
                            let r = min(w, h) * 0.28
                            let body = Path(ellipseIn: CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2))
                            ctx.fill(body, with: .color(Color(hex: 0xFFB55A)))
                            ctx.stroke(body, with: .color(Color(hex: 0xE07C18)), lineWidth: 1.8)

                            var leaf = Path()
                            leaf.move(to: CGPoint(x: cx, y: cy - r))
                            leaf.addQuadCurve(to: CGPoint(x: cx + r * 0.65, y: cy - r * 1.1), control: CGPoint(x: cx + r * 0.55, y: cy - r * 1.6))
                            leaf.closeSubpath()
                            ctx.fill(leaf, with: .color(WordwayColors.meadowDeep))

                            let faceInk = Color(hex: 0x9E4909)
                            if winkingVariant % 2 == 0 {
                                ctx.fill(Path(ellipseIn: CGRect(x: cx - r * 0.42, y: cy - r * 0.14, width: r * 0.22, height: r * 0.22)), with: .color(faceInk))
                            } else {
                                var lw = Path()
                                lw.move(to: CGPoint(x: cx - r * 0.44, y: cy - r * 0.16))
                                lw.addLine(to: CGPoint(x: cx - r * 0.22, y: cy - r * 0.03))
                                lw.addLine(to: CGPoint(x: cx - r * 0.44, y: cy + r * 0.10))
                                ctx.stroke(lw, with: .color(faceInk), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))
                            }
                            var rw = Path()
                            rw.move(to: CGPoint(x: cx + r * 0.44, y: cy - r * 0.16))
                            rw.addLine(to: CGPoint(x: cx + r * 0.22, y: cy - r * 0.03))
                            rw.addLine(to: CGPoint(x: cx + r * 0.44, y: cy + r * 0.10))
                            ctx.stroke(rw, with: .color(faceInk), style: StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round))

                            var smile = Path()
                            smile.addArc(center: CGPoint(x: cx, y: cy + r * 0.08), radius: r * 0.18, startAngle: .degrees(20), endAngle: .degrees(160), clockwise: false)
                            ctx.stroke(smile, with: .color(faceInk), style: StrokeStyle(lineWidth: 1.8, lineCap: .round))
                        }
                        .padding(8)
                    )
                    .padding(.bottom, 4)
            }
        }
        .buttonStyle(.plain)
    }
}

/// Celebratory sparkle burst triggered whenever `triggerKey` increments.
struct WordwayCelebrationBurst: View {
    let triggerKey: Int
    @State private var progress: Double = 1.0

    var body: some View {
        Group {
            if triggerKey > 0 && progress < 1.0 {
                Canvas { ctx, size in
                    let cx = size.width * 0.5
                    let cy = size.height * 0.36
                    let maxDist = min(size.width, size.height) * 0.42
                    let fade = max(0, 1.0 - progress)
                    let colors = [
                        WordwayColors.brandTangerine,
                        WordwayColors.actionGreenPrimary,
                        WordwayColors.sunGold,
                        WordwayColors.accentBlueInk,
                        WordwayColors.actionOrangePrimary,
                    ]
                    for i in 0..<16 {
                        let angle = (2.0 * Double.pi * Double(i) / 16.0) + (i % 2 == 0 ? 0.14 : -0.1)
                        let speed = 0.65 + Double(i % 3) * 0.18
                        let dist = maxDist * speed * (1.0 - pow(1.0 - progress, 2))
                        let px = cx + CGFloat(cos(angle) * dist)
                        let py = cy + CGFloat(sin(angle) * dist) + CGFloat(46.0 * progress * progress)
                        let col = colors[i % colors.count].opacity(fade)
                        drawFourPointStar(ctx: &ctx, center: CGPoint(x: px, y: py), radius: CGFloat(max(2.0, 7.0 * fade)), color: col)
                    }
                }
                .allowsHitTesting(false)
            }
        }
        .onChange(of: triggerKey) { _ in
            progress = 0.0
            withAnimation(.linear(duration: 0.75)) {
                progress = 1.0
            }
        }
    }
}

struct WordwayCalendarBadge: View {
    var size: CGFloat = 34
    var body: some View {
        Canvas { ctx, sz in
            let w = sz.width
            let h = sz.height
            ctx.fill(
                Path(roundedRect: CGRect(x: w * 0.08, y: h * 0.18, width: w * 0.84, height: h * 0.76), cornerRadius: w * 0.22),
                with: .color(WordwayColors.brandTangerine)
            )
            ctx.fill(
                Path(roundedRect: CGRect(x: w * 0.18, y: h * 0.42, width: w * 0.64, height: h * 0.42), cornerRadius: w * 0.12),
                with: .color(WordwayColors.surfaceElevated)
            )
            var rings = Path()
            rings.move(to: CGPoint(x: w * 0.32, y: h * 0.08)); rings.addLine(to: CGPoint(x: w * 0.32, y: h * 0.28))
            rings.move(to: CGPoint(x: w * 0.68, y: h * 0.08)); rings.addLine(to: CGPoint(x: w * 0.68, y: h * 0.28))
            ctx.stroke(rings, with: .color(WordwayColors.actionOrangePrimary), style: StrokeStyle(lineWidth: 2.8, lineCap: .round))
        }
        .frame(width: size, height: size)
    }
}

struct WordwaySproutBadge: View {
    var size: CGFloat = 20
    var body: some View {
        Canvas { ctx, sz in
            let w = sz.width
            let h = sz.height
            var stem = Path()
            stem.move(to: CGPoint(x: w * 0.5, y: h * 0.88))
            stem.addLine(to: CGPoint(x: w * 0.5, y: h * 0.46))
            ctx.stroke(stem, with: .color(WordwayColors.actionGreenPrimary), style: StrokeStyle(lineWidth: 2.2, lineCap: .round))

            var left = Path()
            left.move(to: CGPoint(x: w * 0.5, y: h * 0.46))
            left.addQuadCurve(to: CGPoint(x: w * 0.12, y: h * 0.40), control: CGPoint(x: w * 0.10, y: h * 0.12))
            left.addQuadCurve(to: CGPoint(x: w * 0.5, y: h * 0.46), control: CGPoint(x: w * 0.28, y: h * 0.58))
            ctx.fill(left, with: .color(WordwayColors.brandGreen))

            var right = Path()
            right.move(to: CGPoint(x: w * 0.5, y: h * 0.46))
            right.addQuadCurve(to: CGPoint(x: w * 0.88, y: h * 0.38), control: CGPoint(x: w * 0.90, y: h * 0.10))
            right.addQuadCurve(to: CGPoint(x: w * 0.5, y: h * 0.46), control: CGPoint(x: w * 0.72, y: h * 0.58))
            ctx.fill(right, with: .color(WordwayColors.actionGreenPrimary))
        }
        .frame(width: size, height: size)
    }
}

struct WordwaySectionStarBadge: View {
    var body: some View {
        HStack(spacing: 4) {
            Canvas { ctx, sz in
                var rays = Path()
                rays.move(to: CGPoint(x: sz.width, y: sz.height * 0.28)); rays.addLine(to: CGPoint(x: 2, y: sz.height * 0.10))
                rays.move(to: CGPoint(x: sz.width, y: sz.height * 0.72)); rays.addLine(to: CGPoint(x: 2, y: sz.height * 0.82))
                ctx.stroke(rays, with: .color(WordwayColors.brandTangerine), style: StrokeStyle(lineWidth: 2.4, lineCap: .round))
            }
            .frame(width: 12, height: 22)

            Circle()
                .fill(WordwayColors.brandTangerine)
                .frame(width: 28, height: 28)
                .overlay(WordwayIcon(glyph: .star, tint: WordwayColors.inkOnDark, size: 16, filled: true))
        }
    }
}

struct WordwayMascotThinkingBanner: View {
    let text: String
    var pose: WordwayMascotPose = .thinking
    var progress: Double = 0.72

    var body: some View {
        WordwayCard(
            cornerRadius: 20,
            padding: 14,
            background: WordwayColors.heroPeachBg,
            borderColor: WordwayColors.borderTonal
        ) {
            HStack(spacing: 12) {
                WordwayMascotView(pose: pose, height: 64, animated: true, showShadow: false)
                VStack(alignment: .leading, spacing: 8) {
                    Text(text)
                        .font(WordwayFonts.titleSmall)
                        .foregroundColor(WordwayColors.inkWarmBrown)
                    WordwayProgressBar(progress: progress, fillColor: WordwayColors.brandTangerine, height: 12)
                }
            }
        }
    }
}
