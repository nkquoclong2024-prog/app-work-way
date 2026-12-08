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
