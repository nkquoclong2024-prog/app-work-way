import SwiftUI

/// Unified geometric vector icon set matching Android `WordwayIcons.kt` (2.2pt rounded strokes).
enum WordwayIconGlyph {
    case home
    case library
    case camera
    case gamepad
    case sparkle
    case settings
    case speaker
    case mic
    case photo
    case star
    case check
    case back
    case forward
    case plus
    case trash
    case share
    case flag
    case refresh
    case hint
    case close
    case scenarios
    case chevronDown
    case chevronUp
    case edit
    case keyboard
    case heart
    case search

    var defaultAccessibilityLabelVi: String {
        switch self {
        case .home: return "Trang chủ"
        case .library: return "Bộ thẻ"
        case .camera: return "Camera"
        case .gamepad: return "Trò chơi"
        case .sparkle: return "Khám phá"
        case .settings: return "Cài đặt"
        case .speaker: return "Nghe phát âm"
        case .mic: return "Chạm để nói"
        case .photo: return "Ảnh"
        case .star: return "Đánh dấu"
        case .check: return "Xác nhận"
        case .back: return "Quay lại"
        case .forward: return "Tiếp tục"
        case .plus: return "Thêm mới"
        case .trash: return "Xóa"
        case .share: return "Gửi thẻ"
        case .flag: return "Báo cáo"
        case .refresh: return "Làm mới"
        case .hint: return "Gợi ý"
        case .close: return "Đóng"
        case .scenarios: return "Tình huống"
        case .chevronDown: return "Mở rộng"
        case .chevronUp: return "Thu gọn"
        case .edit: return "Chỉnh sửa"
        case .keyboard: return "Nhập câu hỏi"
        case .heart: return "Moments"
        case .search: return "Tìm kiếm"
        }
    }
}

struct WordwayIcon: View {
    let glyph: WordwayIconGlyph
    let tint: Color
    var size: CGFloat = 20
    var filled: Bool = false
    var strokeWidth: CGFloat = 2.2

    var body: some View {
        Canvas { ctx, canvasSize in
            let w = canvasSize.width
            let h = canvasSize.height
            let style = StrokeStyle(lineWidth: strokeWidth, lineCap: .round, lineJoin: .round)

            switch glyph {
            case .home:
                var house = Path()
                house.move(to: CGPoint(x: w * 0.14, y: h * 0.46))
                house.addLine(to: CGPoint(x: w * 0.5, y: h * 0.16))
                house.addLine(to: CGPoint(x: w * 0.86, y: h * 0.46))
                house.addLine(to: CGPoint(x: w * 0.86, y: h * 0.86))
                house.addLine(to: CGPoint(x: w * 0.14, y: h * 0.86))
                house.closeSubpath()
                if filled { ctx.fill(house, with: .color(tint.opacity(0.18))) }
                ctx.stroke(house, with: .color(tint), style: style)
                var door = Path()
                door.move(to: CGPoint(x: w * 0.41, y: h * 0.86))
                door.addLine(to: CGPoint(x: w * 0.41, y: h * 0.6))
                door.move(to: CGPoint(x: w * 0.59, y: h * 0.86))
                door.addLine(to: CGPoint(x: w * 0.59, y: h * 0.6))
                ctx.stroke(door, with: .color(tint), style: style)

            case .library:
                let rect = Path(roundedRect: CGRect(x: w * 0.12, y: h * 0.16, width: w * 0.76, height: h * 0.68), cornerRadius: w * 0.16)
                if filled { ctx.fill(rect, with: .color(tint.opacity(0.18))) }
                ctx.stroke(rect, with: .color(tint), style: style)
                var lines = Path()
                lines.move(to: CGPoint(x: w * 0.34, y: h * 0.32))
                lines.addLine(to: CGPoint(x: w * 0.34, y: h * 0.68))
                lines.move(to: CGPoint(x: w * 0.5, y: h * 0.32))
                lines.addLine(to: CGPoint(x: w * 0.5, y: h * 0.68))
                lines.move(to: CGPoint(x: w * 0.64, y: h * 0.34))
                lines.addLine(to: CGPoint(x: w * 0.71, y: h * 0.66))
                ctx.stroke(lines, with: .color(tint), style: style)

            case .camera:
                let body = Path(roundedRect: CGRect(x: w * 0.1, y: h * 0.27, width: w * 0.8, height: h * 0.56), cornerRadius: w * 0.18)
                ctx.stroke(body, with: .color(tint), style: style)
                var bump = Path()
                bump.move(to: CGPoint(x: w * 0.33, y: h * 0.27))
                bump.addLine(to: CGPoint(x: w * 0.4, y: h * 0.15))
                bump.addLine(to: CGPoint(x: w * 0.6, y: h * 0.15))
                bump.addLine(to: CGPoint(x: w * 0.67, y: h * 0.27))
                ctx.stroke(bump, with: .color(tint), style: style)
                let lens = Path(ellipseIn: CGRect(x: w * 0.35, y: h * 0.4, width: w * 0.3, height: h * 0.3))
                ctx.stroke(lens, with: .color(tint), style: style)
                let dot = Path(ellipseIn: CGRect(x: w * 0.71, y: h * 0.35, width: w * 0.08, height: h * 0.08))
                ctx.fill(dot, with: .color(tint))

            case .gamepad:
                let pad = Path(roundedRect: CGRect(x: w * 0.1, y: h * 0.28, width: w * 0.8, height: h * 0.48), cornerRadius: w * 0.24)
                if filled { ctx.fill(pad, with: .color(tint.opacity(0.18))) }
                ctx.stroke(pad, with: .color(tint), style: style)
                var cross = Path()
                cross.move(to: CGPoint(x: w * 0.25, y: h * 0.52))
                cross.addLine(to: CGPoint(x: w * 0.41, y: h * 0.52))
                cross.move(to: CGPoint(x: w * 0.33, y: h * 0.44))
                cross.addLine(to: CGPoint(x: w * 0.33, y: h * 0.6))
                ctx.stroke(cross, with: .color(tint), style: style)
                ctx.fill(Path(ellipseIn: CGRect(x: w * 0.61, y: h * 0.42, width: w * 0.09, height: h * 0.09)), with: .color(tint))
                ctx.fill(Path(ellipseIn: CGRect(x: w * 0.7, y: h * 0.52, width: w * 0.09, height: h * 0.09)), with: .color(tint))

            case .sparkle:
                var star = Path()
                star.move(to: CGPoint(x: w * 0.5, y: h * 0.12))
                star.addLine(to: CGPoint(x: w * 0.61, y: h * 0.39))
                star.addLine(to: CGPoint(x: w * 0.88, y: h * 0.5))
                star.addLine(to: CGPoint(x: w * 0.61, y: h * 0.61))
                star.addLine(to: CGPoint(x: w * 0.5, y: h * 0.88))
                star.addLine(to: CGPoint(x: w * 0.39, y: h * 0.61))
                star.addLine(to: CGPoint(x: w * 0.12, y: h * 0.5))
                star.addLine(to: CGPoint(x: w * 0.39, y: h * 0.39))
                star.closeSubpath()
                if filled { ctx.fill(star, with: .color(tint.opacity(0.22))) }
                ctx.stroke(star, with: .color(tint), style: style)

            case .settings:
                let ys: [CGFloat] = [0.24, 0.5, 0.76]
                let knobs: [CGFloat] = [0.68, 0.34, 0.62]
                for idx in 0..<3 {
                    var line = Path()
                    line.move(to: CGPoint(x: w * 0.12, y: h * ys[idx]))
                    line.addLine(to: CGPoint(x: w * 0.88, y: h * ys[idx]))
                    ctx.stroke(line, with: .color(tint), style: style)
                    let knob = Path(ellipseIn: CGRect(x: w * knobs[idx] - w * 0.1, y: h * ys[idx] - h * 0.1, width: w * 0.2, height: h * 0.2))
                    ctx.fill(knob, with: .color(WordwayColors.brandTangerine))
                    ctx.stroke(knob, with: .color(tint), style: style)
                }

            case .speaker:
                var cone = Path()
                cone.move(to: CGPoint(x: w * 0.16, y: h * 0.38))
                cone.addLine(to: CGPoint(x: w * 0.34, y: h * 0.38))
                cone.addLine(to: CGPoint(x: w * 0.54, y: h * 0.2))
                cone.addLine(to: CGPoint(x: w * 0.54, y: h * 0.8))
                cone.addLine(to: CGPoint(x: w * 0.34, y: h * 0.62))
                cone.addLine(to: CGPoint(x: w * 0.16, y: h * 0.62))
                cone.closeSubpath()
                if filled { ctx.fill(cone, with: .color(tint.opacity(0.2))) }
                ctx.stroke(cone, with: .color(tint), style: style)
                var wave = Path()
                wave.addArc(center: CGPoint(x: w * 0.56, y: h * 0.5), radius: w * 0.16, startAngle: .degrees(-45), endAngle: .degrees(45), clockwise: false)
                ctx.stroke(wave, with: .color(tint), style: style)
                var wave2 = Path()
                wave2.addArc(center: CGPoint(x: w * 0.56, y: h * 0.5), radius: w * 0.28, startAngle: .degrees(-50), endAngle: .degrees(50), clockwise: false)
                ctx.stroke(wave2, with: .color(tint), style: style)

            case .mic:
                let cap = Path(roundedRect: CGRect(x: w * 0.35, y: h * 0.14, width: w * 0.3, height: h * 0.44), cornerRadius: w * 0.15)
                ctx.stroke(cap, with: .color(tint), style: style)
                var stand = Path()
                stand.addArc(center: CGPoint(x: w * 0.5, y: h * 0.52), radius: w * 0.25, startAngle: .degrees(0), endAngle: .degrees(180), clockwise: false)
                stand.move(to: CGPoint(x: w * 0.5, y: h * 0.77))
                stand.addLine(to: CGPoint(x: w * 0.5, y: h * 0.88))
                stand.move(to: CGPoint(x: w * 0.34, y: h * 0.88))
                stand.addLine(to: CGPoint(x: w * 0.66, y: h * 0.88))
                ctx.stroke(stand, with: .color(tint), style: style)

            case .photo:
                let frame = Path(roundedRect: CGRect(x: w * 0.12, y: h * 0.18, width: w * 0.76, height: h * 0.64), cornerRadius: w * 0.16)
                ctx.stroke(frame, with: .color(tint), style: style)
                ctx.fill(Path(ellipseIn: CGRect(x: w * 0.27, y: h * 0.31, width: w * 0.14, height: h * 0.14)), with: .color(tint))
                var hills = Path()
                hills.move(to: CGPoint(x: w * 0.18, y: h * 0.74))
                hills.addLine(to: CGPoint(x: w * 0.44, y: h * 0.48))
                hills.addLine(to: CGPoint(x: w * 0.62, y: h * 0.64))
                hills.addLine(to: CGPoint(x: w * 0.74, y: h * 0.54))
                hills.addLine(to: CGPoint(x: w * 0.84, y: h * 0.74))
                ctx.stroke(hills, with: .color(tint), style: style)

            case .star:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.5, y: h * 0.12))
                p.addLine(to: CGPoint(x: w * 0.62, y: h * 0.38))
                p.addLine(to: CGPoint(x: w * 0.89, y: h * 0.41))
                p.addLine(to: CGPoint(x: w * 0.69, y: h * 0.6))
                p.addLine(to: CGPoint(x: w * 0.74, y: h * 0.87))
                p.addLine(to: CGPoint(x: w * 0.5, y: h * 0.73))
                p.addLine(to: CGPoint(x: w * 0.26, y: h * 0.87))
                p.addLine(to: CGPoint(x: w * 0.31, y: h * 0.6))
                p.addLine(to: CGPoint(x: w * 0.11, y: h * 0.41))
                p.addLine(to: CGPoint(x: w * 0.38, y: h * 0.38))
                p.closeSubpath()
                if filled { ctx.fill(p, with: .color(tint)) } else { ctx.stroke(p, with: .color(tint), style: style) }

            case .check:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.2, y: h * 0.52))
                p.addLine(to: CGPoint(x: w * 0.42, y: h * 0.74))
                p.addLine(to: CGPoint(x: w * 0.82, y: h * 0.28))
                ctx.stroke(p, with: .color(tint), style: style)

            case .back:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.78, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.24, y: h * 0.5))
                p.move(to: CGPoint(x: w * 0.46, y: h * 0.26))
                p.addLine(to: CGPoint(x: w * 0.22, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.46, y: h * 0.74))
                ctx.stroke(p, with: .color(tint), style: style)

            case .forward:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.22, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.76, y: h * 0.5))
                p.move(to: CGPoint(x: w * 0.54, y: h * 0.26))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.54, y: h * 0.74))
                ctx.stroke(p, with: .color(tint), style: style)

            case .plus:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.5, y: h * 0.2))
                p.addLine(to: CGPoint(x: w * 0.5, y: h * 0.8))
                p.move(to: CGPoint(x: w * 0.2, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.8, y: h * 0.5))
                ctx.stroke(p, with: .color(tint), style: style)

            case .trash:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.18, y: h * 0.28))
                p.addLine(to: CGPoint(x: w * 0.82, y: h * 0.28))
                p.move(to: CGPoint(x: w * 0.38, y: h * 0.18))
                p.addLine(to: CGPoint(x: w * 0.62, y: h * 0.18))
                p.addRoundedRect(in: CGRect(x: w * 0.26, y: h * 0.28, width: w * 0.48, height: h * 0.56), cornerSize: CGSize(width: w * 0.1, height: h * 0.1))
                p.move(to: CGPoint(x: w * 0.42, y: h * 0.44))
                p.addLine(to: CGPoint(x: w * 0.42, y: h * 0.7))
                p.move(to: CGPoint(x: w * 0.58, y: h * 0.44))
                p.addLine(to: CGPoint(x: w * 0.58, y: h * 0.7))
                ctx.stroke(p, with: .color(tint), style: style)

            case .share:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.18, y: h * 0.5))
                p.addLine(to: CGPoint(x: w * 0.84, y: h * 0.18))
                p.addLine(to: CGPoint(x: w * 0.66, y: h * 0.84))
                p.addLine(to: CGPoint(x: w * 0.48, y: h * 0.58))
                p.closeSubpath()
                ctx.stroke(p, with: .color(tint), style: style)

            case .flag:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.24, y: h * 0.16))
                p.addLine(to: CGPoint(x: w * 0.24, y: h * 0.86))
                p.move(to: CGPoint(x: w * 0.24, y: h * 0.2))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.2))
                p.addLine(to: CGPoint(x: w * 0.66, y: h * 0.38))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.56))
                p.addLine(to: CGPoint(x: w * 0.24, y: h * 0.56))
                ctx.stroke(p, with: .color(tint), style: style)

            case .refresh:
                var p = Path()
                p.addArc(center: CGPoint(x: w * 0.5, y: h * 0.5), radius: w * 0.32, startAngle: .degrees(35), endAngle: .degrees(325), clockwise: false)
                ctx.stroke(p, with: .color(tint), style: style)
                var head = Path()
                head.move(to: CGPoint(x: w * 0.68, y: h * 0.16))
                head.addLine(to: CGPoint(x: w * 0.82, y: h * 0.3))
                head.addLine(to: CGPoint(x: w * 0.64, y: h * 0.36))
                ctx.stroke(head, with: .color(tint), style: style)

            case .hint:
                let bulb = Path(ellipseIn: CGRect(x: w * 0.24, y: h * 0.14, width: w * 0.52, height: h * 0.52))
                ctx.stroke(bulb, with: .color(tint), style: style)
                var base = Path()
                base.move(to: CGPoint(x: w * 0.38, y: h * 0.72))
                base.addLine(to: CGPoint(x: w * 0.62, y: h * 0.72))
                base.move(to: CGPoint(x: w * 0.42, y: h * 0.84))
                base.addLine(to: CGPoint(x: w * 0.58, y: h * 0.84))
                ctx.stroke(base, with: .color(tint), style: style)

            case .close:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.24, y: h * 0.24))
                p.addLine(to: CGPoint(x: w * 0.76, y: h * 0.76))
                p.move(to: CGPoint(x: w * 0.76, y: h * 0.24))
                p.addLine(to: CGPoint(x: w * 0.24, y: h * 0.76))
                ctx.stroke(p, with: .color(tint), style: style)

            case .scenarios:
                var bubble = Path()
                bubble.move(to: CGPoint(x: w * 0.16, y: h * 0.24))
                bubble.addLine(to: CGPoint(x: w * 0.84, y: h * 0.24))
                bubble.addLine(to: CGPoint(x: w * 0.84, y: h * 0.68))
                bubble.addLine(to: CGPoint(x: w * 0.44, y: h * 0.68))
                bubble.addLine(to: CGPoint(x: w * 0.24, y: h * 0.84))
                bubble.addLine(to: CGPoint(x: w * 0.28, y: h * 0.68))
                bubble.addLine(to: CGPoint(x: w * 0.16, y: h * 0.68))
                bubble.closeSubpath()
                ctx.stroke(bubble, with: .color(tint), style: style)
                var lines = Path()
                lines.move(to: CGPoint(x: w * 0.32, y: h * 0.42))
                lines.addLine(to: CGPoint(x: w * 0.68, y: h * 0.42))
                lines.move(to: CGPoint(x: w * 0.32, y: h * 0.54))
                lines.addLine(to: CGPoint(x: w * 0.56, y: h * 0.54))
                ctx.stroke(lines, with: .color(tint), style: style)

            case .chevronDown:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.22, y: h * 0.38))
                p.addLine(to: CGPoint(x: w * 0.5, y: h * 0.66))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.38))
                ctx.stroke(p, with: .color(tint), style: style)

            case .chevronUp:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.22, y: h * 0.62))
                p.addLine(to: CGPoint(x: w * 0.5, y: h * 0.34))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.62))
                ctx.stroke(p, with: .color(tint), style: style)

            case .edit:
                var p = Path()
                p.move(to: CGPoint(x: w * 0.20, y: h * 0.80))
                p.addLine(to: CGPoint(x: w * 0.34, y: h * 0.76))
                p.addLine(to: CGPoint(x: w * 0.78, y: h * 0.32))
                p.addLine(to: CGPoint(x: w * 0.68, y: h * 0.22))
                p.addLine(to: CGPoint(x: w * 0.24, y: h * 0.66))
                p.closeSubpath()
                ctx.stroke(p, with: .color(tint), style: style)

            case .keyboard:
                let rect = CGRect(x: w * 0.12, y: h * 0.24, width: w * 0.76, height: h * 0.52)
                ctx.stroke(Path(roundedRect: rect, cornerRadius: w * 0.12), with: .color(tint), style: style)
                var bar = Path()
                bar.move(to: CGPoint(x: w * 0.30, y: h * 0.60))
                bar.addLine(to: CGPoint(x: w * 0.70, y: h * 0.60))
                ctx.stroke(bar, with: .color(tint), style: style)

            case .heart:
                var heart = Path()
                heart.move(to: CGPoint(x: w * 0.50, y: h * 0.82))
                heart.addCurve(
                    to: CGPoint(x: w * 0.34, y: h * 0.22),
                    control1: CGPoint(x: w * 0.14, y: h * 0.56),
                    control2: CGPoint(x: w * 0.12, y: h * 0.24)
                )
                heart.addCurve(
                    to: CGPoint(x: w * 0.50, y: h * 0.34),
                    control1: CGPoint(x: w * 0.44, y: h * 0.21),
                    control2: CGPoint(x: w * 0.50, y: h * 0.30)
                )
                heart.addCurve(
                    to: CGPoint(x: w * 0.66, y: h * 0.22),
                    control1: CGPoint(x: w * 0.50, y: h * 0.30),
                    control2: CGPoint(x: w * 0.56, y: h * 0.21)
                )
                heart.addCurve(
                    to: CGPoint(x: w * 0.50, y: h * 0.82),
                    control1: CGPoint(x: w * 0.88, y: h * 0.24),
                    control2: CGPoint(x: w * 0.86, y: h * 0.56)
                )
                heart.closeSubpath()
                if filled {
                    ctx.fill(heart, with: .color(tint))
                } else {
                    ctx.stroke(heart, with: .color(tint), style: style)
                }

            case .search:
                let r = w * 0.27
                let lens = Path(ellipseIn: CGRect(x: w * 0.44 - r, y: h * 0.44 - r, width: r * 2, height: r * 2))
                ctx.stroke(lens, with: .color(tint), style: style)
                var handle = Path()
                handle.move(to: CGPoint(x: w * 0.64, y: h * 0.64))
                handle.addLine(to: CGPoint(x: w * 0.85, y: h * 0.85))
                ctx.stroke(handle, with: .color(tint), style: style)
            }
        }
        .frame(width: size, height: size)
    }
}

// MARK: - Chunky Multi-Tone Bottom Navigation Icons & Brand Vectors (ADR-0011)

/// Chunky terracotta-roof Home icon for the docked bottom navigation bar.
struct WordwayTabHomeIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.75))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let stroke = StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)

            var wall = Path()
            wall.move(to: CGPoint(x: w * 0.20, y: h * 0.46))
            wall.addLine(to: CGPoint(x: w * 0.50, y: h * 0.22))
            wall.addLine(to: CGPoint(x: w * 0.80, y: h * 0.46))
            wall.addLine(to: CGPoint(x: w * 0.80, y: h * 0.86))
            wall.addLine(to: CGPoint(x: w * 0.20, y: h * 0.86))
            wall.closeSubpath()
            ctx.fill(wall, with: .color(selected ? Color(hex: 0xFFF3DE) : Color(hex: 0xF3E6D6)))
            ctx.stroke(wall, with: .color(outline), style: stroke)

            let doorRect = CGRect(x: w * 0.40, y: h * 0.56, width: w * 0.20, height: h * 0.30)
            let door = Path(roundedRect: doorRect, cornerRadius: w * 0.08)
            ctx.fill(door, with: .color(selected ? WordwayColors.actionOrangeLip : Color(hex: 0xB88766)))
            ctx.stroke(door, with: .color(outline), style: StrokeStyle(lineWidth: 1.4, lineCap: .round, lineJoin: .round))

            var roof = Path()
            roof.move(to: CGPoint(x: w * 0.10, y: h * 0.49))
            roof.addLine(to: CGPoint(x: w * 0.50, y: h * 0.14))
            roof.addLine(to: CGPoint(x: w * 0.90, y: h * 0.49))
            roof.addLine(to: CGPoint(x: w * 0.80, y: h * 0.54))
            roof.addLine(to: CGPoint(x: w * 0.50, y: h * 0.28))
            roof.addLine(to: CGPoint(x: w * 0.20, y: h * 0.54))
            roof.closeSubpath()
            ctx.fill(roof, with: .color(selected ? Color(hex: 0xE05A2B) : Color(hex: 0xD98B66)))
            ctx.stroke(roof, with: .color(outline), style: stroke)
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.84)
    }
}

/// Chunky golden stacked Card icon for the Review / Collection tab.
struct WordwayTabReviewIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.75))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let stroke = StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)

            let backCard = Path(
                roundedRect: CGRect(x: w * 0.24, y: h * 0.14, width: w * 0.62, height: h * 0.62),
                cornerRadius: w * 0.14
            )
            ctx.fill(backCard, with: .color(selected ? WordwayColors.brandTangerine : Color(hex: 0xE8B488)))
            ctx.stroke(backCard, with: .color(outline), style: stroke)

            let frontCard = Path(
                roundedRect: CGRect(x: w * 0.14, y: h * 0.24, width: w * 0.64, height: h * 0.62),
                cornerRadius: w * 0.14
            )
            ctx.fill(frontCard, with: .color(selected ? WordwayColors.sunGold : Color(hex: 0xF5D782)))
            ctx.stroke(frontCard, with: .color(outline), style: stroke)

            let gloss = Path(
                roundedRect: CGRect(x: w * 0.22, y: h * 0.31, width: w * 0.48, height: h * 0.08),
                cornerRadius: w * 0.04
            )
            ctx.fill(gloss, with: .color(Color.white.opacity(0.55)))

            var lines = Path()
            lines.move(to: CGPoint(x: w * 0.27, y: h * 0.52))
            lines.addLine(to: CGPoint(x: w * 0.65, y: h * 0.52))
            lines.move(to: CGPoint(x: w * 0.27, y: h * 0.66))
            lines.addLine(to: CGPoint(x: w * 0.53, y: h * 0.66))
            ctx.stroke(
                lines,
                with: .color(WordwayColors.inkWarmBrown),
                style: StrokeStyle(lineWidth: 2.0, lineCap: .round)
            )
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.84)
    }
}

/// Chunky warm-orange Camera lens icon for the Camera Ask tab.
struct WordwayTabCameraIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.80))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let stroke = StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)

            var topBump = Path()
            topBump.move(to: CGPoint(x: w * 0.31, y: h * 0.30))
            topBump.addLine(to: CGPoint(x: w * 0.38, y: h * 0.16))
            topBump.addLine(to: CGPoint(x: w * 0.62, y: h * 0.16))
            topBump.addLine(to: CGPoint(x: w * 0.69, y: h * 0.30))
            topBump.closeSubpath()
            ctx.fill(topBump, with: .color(selected ? WordwayColors.actionOrangePrimary : Color(hex: 0xD17C47)))
            ctx.stroke(topBump, with: .color(outline), style: stroke)

            let bodyRect = CGRect(x: w * 0.10, y: h * 0.28, width: w * 0.80, height: h * 0.56)
            let body = Path(roundedRect: bodyRect, cornerRadius: w * 0.18)
            ctx.fill(body, with: .color(selected ? WordwayColors.brandTangerine : Color(hex: 0xEDAE7A)))
            ctx.stroke(body, with: .color(outline), style: stroke)

            let outerLens = Path(ellipseIn: CGRect(x: w * 0.30, y: h * 0.37, width: w * 0.40, height: h * 0.40))
            ctx.fill(outerLens, with: .color(WordwayColors.surfaceElevated))
            ctx.stroke(outerLens, with: .color(outline), style: StrokeStyle(lineWidth: 1.5))

            let innerLens = Path(ellipseIn: CGRect(x: w * 0.37, y: h * 0.44, width: w * 0.26, height: h * 0.26))
            ctx.fill(innerLens, with: .color(selected ? Color(hex: 0x3D261C) : Color(hex: 0x6B584E)))

            let glint = Path(ellipseIn: CGRect(x: w * 0.42, y: h * 0.48, width: w * 0.08, height: h * 0.08))
            ctx.fill(glint, with: .color(Color.white.opacity(0.9)))

            let flashDot = Path(ellipseIn: CGRect(x: w * 0.72, y: h * 0.35, width: w * 0.10, height: h * 0.10))
            ctx.fill(flashDot, with: .color(WordwayColors.sunGold))
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.86)
    }
}

/// Chunky coral/gold Play controller badge icon for the Minigames tab.
struct WordwayTabPlayIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.75))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let stroke = StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)

            let pad = Path(
                roundedRect: CGRect(x: w * 0.09, y: h * 0.25, width: w * 0.82, height: h * 0.52),
                cornerRadius: w * 0.25
            )
            ctx.fill(pad, with: .color(selected ? Color(hex: 0xF46036) : Color(hex: 0xE69578)))
            ctx.stroke(pad, with: .color(outline), style: stroke)

            var dpad = Path()
            dpad.move(to: CGPoint(x: w * 0.24, y: h * 0.51))
            dpad.addLine(to: CGPoint(x: w * 0.42, y: h * 0.51))
            dpad.move(to: CGPoint(x: w * 0.33, y: h * 0.42))
            dpad.addLine(to: CGPoint(x: w * 0.33, y: h * 0.60))
            ctx.stroke(
                dpad,
                with: .color(WordwayColors.sunGold),
                style: StrokeStyle(lineWidth: 2.5, lineCap: .round)
            )

            let btnTop = Path(ellipseIn: CGRect(x: w * 0.60, y: h * 0.38, width: w * 0.12, height: h * 0.12))
            ctx.fill(btnTop, with: .color(WordwayColors.sunGold))
            let btnBottom = Path(ellipseIn: CGRect(x: w * 0.70, y: h * 0.51, width: w * 0.12, height: h * 0.12))
            ctx.fill(btnBottom, with: .color(selected ? WordwayColors.brandGreen : Color(hex: 0xD8E8A8)))
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.84)
    }
}

/// Chunky warm heart-circle icon for the Moments social tab.
struct WordwayTabMomentsIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.75))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let stroke = StrokeStyle(lineWidth: 1.75, lineCap: .round, lineJoin: .round)

            let ring = Path(ellipseIn: CGRect(x: w * 0.10, y: h * 0.10, width: w * 0.80, height: h * 0.80))
            ctx.fill(ring, with: .color(selected ? Color(hex: 0xFFE2CC) : Color(hex: 0xF5E4D6)))
            ctx.stroke(ring, with: .color(outline), style: stroke)

            var heart = Path()
            heart.move(to: CGPoint(x: w * 0.50, y: h * 0.73))
            heart.addCurve(
                to: CGPoint(x: w * 0.36, y: h * 0.31),
                control1: CGPoint(x: w * 0.24, y: h * 0.55),
                control2: CGPoint(x: w * 0.22, y: h * 0.33)
            )
            heart.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.40),
                control1: CGPoint(x: w * 0.44, y: h * 0.30),
                control2: CGPoint(x: w * 0.50, y: h * 0.37)
            )
            heart.addCurve(
                to: CGPoint(x: w * 0.64, y: h * 0.31),
                control1: CGPoint(x: w * 0.50, y: h * 0.37),
                control2: CGPoint(x: w * 0.56, y: h * 0.30)
            )
            heart.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.73),
                control1: CGPoint(x: w * 0.78, y: h * 0.33),
                control2: CGPoint(x: w * 0.76, y: h * 0.55)
            )
            heart.closeSubpath()
            ctx.fill(heart, with: .color(selected ? Color(hex: 0xE85042) : Color(hex: 0xD98278)))
            ctx.stroke(heart, with: .color(outline), style: StrokeStyle(lineWidth: 1.35, lineCap: .round, lineJoin: .round))

            let highlight = Path(ellipseIn: CGRect(x: w * 0.34, y: h * 0.37, width: w * 0.08, height: h * 0.08))
            ctx.fill(highlight, with: .color(Color.white.opacity(0.72)))
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.84)
    }
}

/// Chunky multi-tone sliders icon used when Settings occupies the 5th bottom tab (`enableMoments == false`).
struct WordwayTabSettingsIcon: View {
    var selected: Bool = false
    var isDarkStage: Bool = false
    var size: CGFloat = 26

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            let outline = isDarkStage
                ? (selected ? Color.white : Color.white.opacity(0.75))
                : (selected ? WordwayColors.inkPrimary : WordwayColors.inkSecondary)
            let ys: [CGFloat] = [0.24, 0.50, 0.76]
            let knobs: [CGFloat] = [0.68, 0.32, 0.60]
            let fills: [Color] = [
                WordwayColors.brandTangerine,
                WordwayColors.brandGreen,
                WordwayColors.sunGold,
            ]
            for idx in 0..<3 {
                var rail = Path()
                rail.move(to: CGPoint(x: w * 0.14, y: h * ys[idx]))
                rail.addLine(to: CGPoint(x: w * 0.86, y: h * ys[idx]))
                ctx.stroke(rail, with: .color(outline), style: StrokeStyle(lineWidth: 2.0, lineCap: .round))
                let knob = Path(
                    ellipseIn: CGRect(
                        x: w * knobs[idx] - w * 0.11,
                        y: h * ys[idx] - h * 0.11,
                        width: w * 0.22,
                        height: h * 0.22
                    )
                )
                ctx.fill(knob, with: .color(fills[idx]))
                ctx.stroke(knob, with: .color(outline), style: StrokeStyle(lineWidth: 1.5))
            }
        }
        .frame(width: size, height: size)
        .opacity(selected ? 1.0 : 0.84)
    }
}

/// Authentic 4-color Google "G" vector icon using official `#4285F4`, `#34A853`, `#FBBC05`, `#EA4335` segments.
struct WordwayGoogleLogoIcon: View {
    var size: CGFloat = 20

    var body: some View {
        Canvas { ctx, s in
            let side = min(s.width, s.height)
            let center = CGPoint(x: s.width / 2, y: s.height / 2)
            let strokeWidth = side * 0.205
            let radius = side * 0.365
            let arcStyle = StrokeStyle(lineWidth: strokeWidth, lineCap: .butt, lineJoin: .miter)

            // Red top segment (#EA4335)
            var redArc = Path()
            redArc.addArc(
                center: center,
                radius: radius,
                startAngle: .degrees(205),
                endAngle: .degrees(318),
                clockwise: false
            )
            ctx.stroke(redArc, with: .color(Color(hex: 0xEA4335)), style: arcStyle)

            // Yellow left segment (#FBBC05)
            var yellowArc = Path()
            yellowArc.addArc(
                center: center,
                radius: radius,
                startAngle: .degrees(144),
                endAngle: .degrees(210),
                clockwise: false
            )
            ctx.stroke(yellowArc, with: .color(Color(hex: 0xFBBC05)), style: arcStyle)

            // Green bottom segment (#34A853)
            var greenArc = Path()
            greenArc.addArc(
                center: center,
                radius: radius,
                startAngle: .degrees(40),
                endAngle: .degrees(148),
                clockwise: false
            )
            ctx.stroke(greenArc, with: .color(Color(hex: 0x34A853)), style: arcStyle)

            // Blue lower-right segment (#4285F4) + horizontal crossbar
            let blueColor = Color(hex: 0x4285F4)
            var blueArc = Path()
            blueArc.addArc(
                center: center,
                radius: radius,
                startAngle: .degrees(-6),
                endAngle: .degrees(44),
                clockwise: false
            )
            ctx.stroke(blueArc, with: .color(blueColor), style: arcStyle)

            let barHeight = strokeWidth * 0.92
            let barWidth = radius + strokeWidth * 0.48
            let barRect = CGRect(
                x: center.x - side * 0.01,
                y: center.y - barHeight / 2,
                width: barWidth,
                height: barHeight
            )
            ctx.fill(Path(roundedRect: barRect, cornerRadius: barHeight * 0.14), with: .color(blueColor))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}

/// Chunky warm streak flame badge for the Home top status strip.
struct WordwayFlameIcon: View {
    var active: Bool = true
    var size: CGFloat = 18

    var body: some View {
        Canvas { ctx, s in
            let w = s.width
            let h = s.height
            var outer = Path()
            outer.move(to: CGPoint(x: w * 0.50, y: h * 0.08))
            outer.addCurve(
                to: CGPoint(x: w * 0.84, y: h * 0.60),
                control1: CGPoint(x: w * 0.72, y: h * 0.24),
                control2: CGPoint(x: w * 0.88, y: h * 0.42)
            )
            outer.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.92),
                control1: CGPoint(x: w * 0.82, y: h * 0.80),
                control2: CGPoint(x: w * 0.68, y: h * 0.92)
            )
            outer.addCurve(
                to: CGPoint(x: w * 0.16, y: h * 0.60),
                control1: CGPoint(x: w * 0.32, y: h * 0.92),
                control2: CGPoint(x: w * 0.18, y: h * 0.80)
            )
            outer.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.08),
                control1: CGPoint(x: w * 0.14, y: h * 0.40),
                control2: CGPoint(x: w * 0.34, y: h * 0.24)
            )
            outer.closeSubpath()
            ctx.fill(outer, with: .color(active ? Color(hex: 0xF46036) : WordwayColors.borderInteractive))

            var inner = Path()
            inner.move(to: CGPoint(x: w * 0.50, y: h * 0.42))
            inner.addCurve(
                to: CGPoint(x: w * 0.68, y: h * 0.72),
                control1: CGPoint(x: w * 0.64, y: h * 0.52),
                control2: CGPoint(x: w * 0.70, y: h * 0.62)
            )
            inner.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.86),
                control1: CGPoint(x: w * 0.66, y: h * 0.82),
                control2: CGPoint(x: w * 0.58, y: h * 0.86)
            )
            inner.addCurve(
                to: CGPoint(x: w * 0.32, y: h * 0.72),
                control1: CGPoint(x: w * 0.42, y: h * 0.86),
                control2: CGPoint(x: w * 0.34, y: h * 0.82)
            )
            inner.addCurve(
                to: CGPoint(x: w * 0.50, y: h * 0.42),
                control1: CGPoint(x: w * 0.30, y: h * 0.62),
                control2: CGPoint(x: w * 0.36, y: h * 0.52)
            )
            inner.closeSubpath()
            ctx.fill(inner, with: .color(active ? WordwayColors.sunGold : WordwayColors.surfaceMuted))
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
