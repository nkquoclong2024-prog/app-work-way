import SwiftUI
#if canImport(UIKit)
import UIKit
#endif
import WordwayShared

/// 100% custom Tactile Crisp design system matching Android `WordwayTheme.kt`
/// (zero stock UIKit control styling, zero blurry shadows; crisp borders + hard 3D lips).
/// Color tokens live in `WordwayColors.swift` so both `WordwayApp` and the Widget extension share them.
enum WordwayFonts {
    static let displayMetric: Font = .custom("Nunito-ExtraBold", size: 34, relativeTo: .largeTitle)
    static let headlineLarge: Font = .custom("Nunito-ExtraBold", size: 26, relativeTo: .title)
    static let headlineSmall: Font = .custom("Nunito-Bold", size: 22, relativeTo: .title2)
    static let titleLarge: Font = .custom("Nunito-Bold", size: 19, relativeTo: .title3)
    static let titleMedium: Font = .custom("BeVietnamPro-SemiBold", size: 16, relativeTo: .headline)
    static let titleSmall: Font = .custom("BeVietnamPro-SemiBold", size: 14, relativeTo: .subheadline)
    static let bodyLarge: Font = .custom("BeVietnamPro-Regular", size: 16, relativeTo: .body)
    static let bodyMedium: Font = .custom("BeVietnamPro-Regular", size: 14, relativeTo: .subheadline)
    static let bodySmall: Font = .custom("BeVietnamPro-Regular", size: 13, relativeTo: .footnote)
    static let labelButton: Font = .custom("Nunito-ExtraBold", size: 15, relativeTo: .headline)
    static let labelChip: Font = .custom("BeVietnamPro-SemiBold", size: 12, relativeTo: .caption)
    static let labelNav: Font = .custom("BeVietnamPro-SemiBold", size: 11, relativeTo: .caption2)
}

@MainActor
enum WordwayHaptics {
    static var isEnabled: Bool = true

    static func impact(_ style: UIImpactFeedbackGenerator.FeedbackStyle = .medium, enabled: Bool? = nil) {
        guard enabled ?? isEnabled else { return }
        #if canImport(UIKit)
        UIImpactFeedbackGenerator(style: style).impactOccurred()
        #endif
    }

    static func selection(enabled: Bool? = nil) {
        guard enabled ?? isEnabled else { return }
        #if canImport(UIKit)
        UISelectionFeedbackGenerator().selectionChanged()
        #endif
    }

    static func success(enabled: Bool? = nil) {
        guard enabled ?? isEnabled else { return }
        #if canImport(UIKit)
        UINotificationFeedbackGenerator().notificationOccurred(.success)
        #endif
    }

    static func warning(enabled: Bool? = nil) {
        guard enabled ?? isEnabled else { return }
        #if canImport(UIKit)
        UINotificationFeedbackGenerator().notificationOccurred(.warning)
        #endif
    }

    static func error(enabled: Bool? = nil) {
        guard enabled ?? isEnabled else { return }
        #if canImport(UIKit)
        UINotificationFeedbackGenerator().notificationOccurred(.error)
        #endif
    }
}

enum WordwayNavTab: String, CaseIterable, Identifiable {
    case home
    case learn
    case camera
    case moments
    case settings

    var id: String { rawValue }

    var shortLabel: String {
        switch self {
        case .home: return "Trang chủ"
        case .learn: return "Học tập"
        case .camera: return "Chụp"
        case .moments: return "Moments"
        case .settings: return "Cài đặt"
        }
    }
}

enum WordwayButtonTone {
    case tangerine
    case burntOrange
    case success
    case danger
}

struct WordwayDivider: View {
    var body: some View {
        Rectangle()
            .fill(WordwayColors.borderCrisp)
            .frame(height: 1)
    }
}

struct WordwayPrimaryButton: View {
    let text: String
    var icon: WordwayIconGlyph? = nil
    var tone: WordwayButtonTone = .tangerine
    var compact: Bool = false
    var enabled: Bool = true
    let action: () -> Void

    private var palette: (face: Color, lip: Color, ink: Color, border: Color?) {
        switch tone {
        case .tangerine:
            return (
                WordwayColors.brandTangerine,
                WordwayColors.brandTangerineLip,
                WordwayColors.inkPrimary,
                WordwayColors.brandTangerineBorder
            )
        case .burntOrange:
            return (WordwayColors.actionOrangePrimary, WordwayColors.actionOrangeLip, WordwayColors.inkOnDark, nil)
        case .success:
            return (WordwayColors.actionGreenPrimary, WordwayColors.actionGreenLip, WordwayColors.inkOnDark, nil)
        case .danger:
            return (WordwayColors.dangerPrimary, WordwayColors.dangerLip, WordwayColors.inkOnDark, nil)
        }
    }

    var body: some View {
        let ink = enabled ? palette.ink : WordwayColors.inkTertiary
        Button {
            WordwayHaptics.impact(.medium)
            action()
        } label: {
            HStack(spacing: 8) {
                if let icon {
                    WordwayIcon(glyph: icon, tint: ink, size: 18)
                }
                Text(text)
                    .font(WordwayFonts.labelButton)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(
            WordwayTactileButtonStyle(
                faceColor: enabled ? palette.face : WordwayColors.surfaceMuted,
                lipColor: enabled ? palette.lip : WordwayColors.lipNeutral,
                inkColor: ink,
                borderColor: enabled ? palette.border : nil,
                borderWidth: 1.5,
                height: compact ? 44 : 50,
                lipDepth: compact ? 3 : 4
            )
        )
        .disabled(!enabled)
    }
}

struct WordwaySecondaryButton: View {
    let text: String
    var icon: WordwayIconGlyph? = nil
    var compact: Bool = false
    var enabled: Bool = true
    var lipColor: Color = WordwayColors.lipNeutral
    var borderColor: Color = WordwayColors.borderCrisp
    var inkColor: Color = WordwayColors.inkPrimary
    let action: () -> Void

    var body: some View {
        let resolvedInk = enabled ? inkColor : WordwayColors.inkTertiary
        Button {
            WordwayHaptics.impact(.light)
            action()
        } label: {
            HStack(spacing: 7) {
                if let icon {
                    WordwayIcon(glyph: icon, tint: resolvedInk, size: 18)
                }
                Text(text)
                    .font(WordwayFonts.labelButton)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity)
        }
        .buttonStyle(
            WordwayTactileButtonStyle(
                faceColor: enabled ? WordwayColors.surfaceElevated : WordwayColors.surfaceMuted,
                lipColor: enabled ? lipColor : WordwayColors.lipNeutral,
                inkColor: resolvedInk,
                borderColor: enabled ? borderColor : WordwayColors.borderCrisp,
                borderWidth: 1.5,
                height: compact ? 44 : 46,
                lipDepth: 3
            )
        )
        .disabled(!enabled)
    }
}

struct WordwayTactileButtonStyle: ButtonStyle {
    let faceColor: Color
    let lipColor: Color
    let inkColor: Color
    var borderColor: Color? = nil
    var borderWidth: CGFloat = 1.5
    let height: CGFloat
    let lipDepth: CGFloat

    func makeBody(configuration: Configuration) -> some View {
        let pressY: CGFloat = configuration.isPressed ? max(1, lipDepth - 1) : 0
        ZStack(alignment: .top) {
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .fill(lipColor)
                .frame(height: height)
                .offset(y: lipDepth)
            configuration.label
                .foregroundColor(inkColor)
                .padding(.horizontal, 14)
                .frame(height: height)
                .background(faceColor)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 16, style: .continuous)
                        .stroke(borderColor ?? .clear, lineWidth: borderWidth)
                )
                .offset(y: pressY)
                .animation(.spring(response: 0.22, dampingFraction: 0.56), value: configuration.isPressed)
        }
        .scaleEffect(configuration.isPressed ? 0.975 : 1.0)
        .animation(.spring(response: 0.22, dampingFraction: 0.56), value: configuration.isPressed)
        .frame(height: height + lipDepth)
    }
}

/// Subtle animated pulse ring overlay shown around active/synthesizing speaker buttons (`ADR-0014`).
/// Respects OS Reduce Motion and background scene phase without using stock UIKit spinners.
struct WordwayTtsPulseRing<S: Shape>: View {
    let active: Bool
    let shape: S
    var tint: Color = WordwayColors.actionOrangePrimary
    var lineWidth: CGFloat = 2.2

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var pulseExpanded: Bool = false

    private var shouldAnimate: Bool {
        active && !reduceMotion && scenePhase == .active
    }

    private func syncAnimation() {
        if shouldAnimate {
            pulseExpanded = false
            withAnimation(.easeOut(duration: 0.95).repeatForever(autoreverses: false)) {
                pulseExpanded = true
            }
        } else {
            withAnimation(.linear(duration: 0.12)) {
                pulseExpanded = false
            }
        }
    }

    var body: some View {
        ZStack {
            if active {
                shape
                    .stroke(tint, lineWidth: lineWidth)
                    .scaleEffect(shouldAnimate && pulseExpanded ? 1.16 : 1.0)
                    .opacity(shouldAnimate ? (pulseExpanded ? 0.0 : 0.72) : 0.65)
                shape
                    .stroke(tint.opacity(0.65), lineWidth: 1.5)
            }
        }
        .allowsHitTesting(false)
        .onAppear { syncAnimation() }
        .onDisappear { pulseExpanded = false }
        .onChange(of: shouldAnimate) { _, _ in syncAnimation() }
    }
}

struct WordwayIconButton: View {
    let glyph: WordwayIconGlyph
    var size: CGFloat = 44
    var cornerRadius: CGFloat = 14
    var faceColor: Color = WordwayColors.surfaceElevated
    var borderColor: Color = WordwayColors.borderCrisp
    var lipColor: Color = WordwayColors.lipNeutral
    var tint: Color = WordwayColors.inkPrimary
    var isActive: Bool = false
    var accessibilityLabelText: String? = nil
    let action: () -> Void

    var body: some View {
        let hitSize = max(44, size)
        let resolvedFace = isActive ? WordwayColors.surfaceWarmActive : faceColor
        let resolvedBorder = isActive ? WordwayColors.actionOrangePrimary : borderColor
        let resolvedTint = isActive ? WordwayColors.actionOrangePrimary : tint
        Button {
            WordwayHaptics.impact(.light)
            action()
        } label: {
            ZStack(alignment: .top) {
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(lipColor)
                    .frame(width: size, height: size)
                    .offset(y: 3)
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .fill(resolvedFace)
                    .frame(width: size, height: size)
                    .overlay(
                        RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                            .stroke(resolvedBorder, lineWidth: isActive ? 2 : 1.5)
                    )
                    .overlay(
                        WordwayTtsPulseRing(
                            active: isActive,
                            shape: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous),
                            tint: WordwayColors.actionOrangePrimary
                        )
                    )
                    .overlay(WordwayIcon(glyph: glyph, tint: resolvedTint, size: 20))
            }
            .frame(width: size, height: size + 3)
            .frame(minWidth: hitSize, minHeight: hitSize)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabelText ?? glyph.defaultAccessibilityLabelVi)
    }
}

struct WordwayTonalChip: View {
    let text: String
    var icon: WordwayIconGlyph? = nil
    var selected: Bool = false
    var selectedBg: Color = WordwayColors.surfaceWarmActive
    var selectedInk: Color = WordwayColors.actionOrangeInk
    var unselectedBg: Color = WordwayColors.surfaceElevated
    var action: (() -> Void)? = nil

    var body: some View {
        let bg = selected ? selectedBg : unselectedBg
        let fg = selected ? selectedInk : WordwayColors.inkSecondary
        let border = selected ? selectedInk.opacity(0.45) : WordwayColors.borderCrisp
        let lip = selected ? selectedInk.opacity(0.35) : WordwayColors.lipNeutral

        let chip = ZStack(alignment: .top) {
            Capsule()
                .fill(lip)
                .padding(.top, 2)
            HStack(spacing: 6) {
                if let icon {
                    WordwayIcon(glyph: icon, tint: fg, size: 15)
                }
                Text(text)
                    .font(WordwayFonts.labelChip)
                    .foregroundColor(fg)
                    .lineLimit(1)
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 8)
            .background(bg)
            .clipShape(Capsule())
            .overlay(Capsule().stroke(border, lineWidth: 1.5))
            .padding(.bottom, 2)
        }
        .fixedSize(horizontal: true, vertical: true)

        if let action {
            Button {
                WordwayHaptics.selection()
                action()
            } label: {
                chip
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityAddTraits(selected ? .isSelected : [])
        } else {
            chip
        }
    }
}

struct WordwayGhostButton: View {
    let text: String
    var icon: WordwayIconGlyph? = nil
    var isDanger: Bool = false
    let action: () -> Void

    var body: some View {
        let fg = isDanger ? WordwayColors.dangerInk : WordwayColors.actionOrangePrimary
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon {
                    WordwayIcon(glyph: icon, tint: fg, size: 16)
                }
                Text(text)
                    .font(WordwayFonts.labelButton)
                    .foregroundColor(fg)
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 44)
        }
        .buttonStyle(.plain)
    }
}

/// Custom Wordway text input replacing stock `.textFieldStyle(.roundedBorder)`.
struct WordwayTextField: View {
    let label: String
    var placeholder: String = ""
    @Binding var text: String
    var leadingIcon: WordwayIconGlyph? = nil
    var clearable: Bool = false
    var numericOnly: Bool = false
    var emailInput: Bool = false
    var monospacedDigits: Bool = false
    var maxLength: Int? = nil
    var centered: Bool = false
    @FocusState private var isFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            if !label.isEmpty {
                Text(label)
                    .font(.custom("BeVietnamPro-SemiBold", size: 13, relativeTo: .footnote))
                    .foregroundColor(isFocused ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
            }
            HStack(spacing: 10) {
                if let leadingIcon {
                    WordwayIcon(
                        glyph: leadingIcon,
                        tint: isFocused ? WordwayColors.actionOrangePrimary : WordwayColors.inkTertiary,
                        size: 18
                    )
                }
                fieldView
                if clearable && !text.isEmpty {
                    Button {
                        text = ""
                    } label: {
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkSecondary, size: 13)
                            .frame(width: 28, height: 28)
                            .background(WordwayColors.surfaceMuted)
                            .clipShape(Circle())
                            .frame(width: 44, height: 44)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Xóa nội dung")
                }
            }
            .padding(.horizontal, centered ? 10 : 14)
            .padding(.vertical, 4)
            .frame(minHeight: 52)
            .background(isFocused ? WordwayColors.surfaceTonal.opacity(0.45) : WordwayColors.surfaceElevated)
            .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .stroke(
                        isFocused ? WordwayColors.actionOrangePrimary : WordwayColors.borderInputRest,
                        lineWidth: isFocused ? 2 : 1.5
                    )
            )
        }
        .onChange(of: text) { _, nextValue in
            var filtered = nextValue
            if numericOnly {
                filtered = String(filtered.filter { $0.isASCII && $0.isNumber })
            }
            if let limit = maxLength, filtered.count > limit {
                filtered = String(filtered.prefix(limit))
            }
            if filtered != nextValue {
                text = filtered
            }
        }
    }

    @ViewBuilder
    private var fieldView: some View {
        let base = TextField(
            "",
            text: $text,
            prompt: Text(placeholder)
                .font(WordwayFonts.bodyLarge)
                .fontWeight(.regular)
                .foregroundColor(WordwayColors.inkPlaceholder)
        )
            .font(WordwayFonts.bodyLarge)
            .foregroundColor(WordwayColors.inkPrimary)
            .tint(WordwayColors.actionOrangePrimary)
            .multilineTextAlignment(centered ? .center : .leading)
            .focused($isFocused)

        #if os(iOS)
        if numericOnly {
            base
                .keyboardType(.numberPad)
                .monospacedDigit()
                .autocorrectionDisabled()
        } else if emailInput {
            base
                .keyboardType(.emailAddress)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
        } else if monospacedDigits {
            base.monospacedDigit()
        } else {
            base
        }
        #else
        if monospacedDigits || numericOnly {
            base.monospacedDigit()
        } else {
            base
        }
        #endif
    }
}

/// Custom Tactile Crisp pill toggle replacing stock iOS green Toggle.
struct WordwayToggle: View {
    @Binding var isOn: Bool
    var enabled: Bool = true
    var accessibilityLabelText: String = "Công tắc"

    var body: some View {
        Button {
            guard enabled else { return }
            WordwayHaptics.selection()
            withAnimation(.easeOut(duration: 0.16)) {
                isOn.toggle()
            }
        } label: {
            let trackBg: Color = {
                if !enabled && isOn { return WordwayColors.actionGreenPrimary.opacity(0.55) }
                if !enabled { return WordwayColors.surfaceMuted }
                return isOn ? WordwayColors.actionGreenPrimary : WordwayColors.surfaceTrack
            }()
            ZStack(alignment: isOn ? .trailing : .leading) {
                Capsule()
                    .fill(trackBg)
                    .frame(width: 54, height: 32)
                    .overlay(
                        Capsule()
                            .stroke(isOn ? WordwayColors.actionGreenLip : WordwayColors.borderCrisp, lineWidth: 1.5)
                    )
                ZStack {
                    Circle()
                        .fill(isOn ? WordwayColors.actionGreenLip : WordwayColors.lipNeutral)
                        .frame(width: 24, height: 24)
                        .offset(y: 1.5)
                    Circle()
                        .fill(WordwayColors.surfaceElevated)
                        .frame(width: 24, height: 24)
                }
                .padding(.horizontal, 3.5)
            }
            .frame(minWidth: 54, minHeight: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .accessibilityLabel(accessibilityLabelText)
        .accessibilityValue(isOn ? "Đang bật" : "Đang tắt")
        .accessibilityAddTraits(.isToggle)
    }
}

/// Chunky Duolingo-style glossy candy progress bar (replaces thin iOS ProgressView).
struct WordwayProgressBar: View {
    let progress: Double
    var fillColor: Color = WordwayColors.brandTangerine
    var height: CGFloat = 12

    var body: some View {
        let clamped = progress.isFinite ? min(1.0, max(0.0, progress)) : 0.0
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule()
                    .fill(WordwayColors.surfaceTrack)
                    .overlay(Capsule().stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                if clamped > 0.0 {
                    let fillWidth = min(geo.size.width, max(height, geo.size.width * clamped))
                    ZStack(alignment: .top) {
                        Capsule().fill(fillColor)
                        Capsule()
                            .fill(Color.white.opacity(0.38))
                            .frame(height: 3)
                            .padding(.horizontal, 6)
                            .padding(.top, 2.5)
                    }
                    .frame(width: fillWidth)
                }
            }
        }
        .frame(height: height)
    }
}

/// Custom Tactile Crisp segmented bar replacing `.pickerStyle(.segmented)`.
struct WordwaySegmentedBar: View {
    let options: [String]
    let selectedIndex: Int
    var multiline: Bool = false
    let onSelectIndex: (Int) -> Void

    var body: some View {
        let itemHeight: CGFloat = multiline ? 46 : 42
        let containerHeight: CGFloat = multiline ? 48 : 44

        HStack(spacing: 4) {
            ForEach(Array(options.enumerated()), id: \.offset) { idx, label in
                let selected = idx == selectedIndex
                Button {
                    WordwayHaptics.selection()
                    onSelectIndex(idx)
                } label: {
                    ZStack(alignment: .top) {
                        if selected {
                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .fill(WordwayColors.lipNeutral)
                                .frame(minHeight: itemHeight, maxHeight: multiline ? nil : itemHeight)
                                .offset(y: 2)
                        }
                        let segmentFont: Font = {
                            if multiline { return WordwayFonts.labelChip }
                            return options.count >= 3 ? WordwayFonts.titleSmall : WordwayFonts.labelButton
                        }()
                        let scaleFloor: CGFloat = {
                            if multiline { return 0.92 }
                            return options.count >= 3 ? 0.85 : 0.90
                        }()
                        Text(label)
                            .font(segmentFont)
                            .monospacedDigit()
                            .foregroundColor(selected ? WordwayColors.actionOrangePrimary : WordwayColors.inkSecondary)
                            .multilineTextAlignment(.center)
                            .lineLimit(multiline ? 2 : 1)
                            .minimumScaleFactor(scaleFloor)
                            .padding(.horizontal, multiline ? 8 : (options.count >= 3 ? 6 : 4))
                            .padding(.vertical, multiline ? 8 : 0)
                            .frame(maxWidth: .infinity, minHeight: itemHeight, maxHeight: multiline ? nil : itemHeight)
                            .background(selected ? WordwayColors.surfaceElevated : Color.clear)
                            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                            .overlay(
                                RoundedRectangle(cornerRadius: 14, style: .continuous)
                                    .stroke(selected ? WordwayColors.borderCrisp : .clear, lineWidth: 1.5)
                            )
                    }
                    .frame(minHeight: containerHeight, maxHeight: multiline ? nil : containerHeight)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(4)
        .background(WordwayColors.surfaceTrack)
        .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 18, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
    }
}

/// Circular tactile close button shared across Storybook bottom sheets & floating dialogs.
struct WordwaySheetCloseButton: View {
    let action: () -> Void

    var body: some View {
        Button {
            WordwayHaptics.selection()
            action()
        } label: {
            ZStack {
                Circle()
                    .fill(WordwayColors.lipNeutral)
                    .frame(width: 36, height: 36)
                    .offset(y: 2)
                Circle()
                    .fill(WordwayColors.surfaceElevated)
                    .frame(width: 36, height: 36)
                    .overlay(Circle().stroke(WordwayColors.borderCrisp, lineWidth: 1.5))
                WordwayIcon(glyph: .close, tint: WordwayColors.inkSecondary, size: 15)
            }
            .frame(width: 44, height: 44)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Đóng")
    }
}

/// Pattern A: Storybook Tactile Bottom Sheet for forms & pickers (full-overlay above bottom pill nav,
/// pastel emblem header with circular close button, vertical drag-to-dismiss).
struct WordwayBottomSheetOverlay<BodyContent: View, FooterContent: View>: View {
    let title: String
    var subtitle: String? = nil
    var badgeIcon: WordwayIconGlyph? = nil
    var badgePose: WordwayMascotPose? = nil
    var headerTint: Color = WordwayColors.heroPeachBg
    var badgeTint: Color = WordwayColors.actionOrangePrimary
    let onDismiss: () -> Void
    @ViewBuilder let bodyContent: () -> BodyContent
    @ViewBuilder let footerContent: () -> FooterContent

    @State private var dragOffset: CGFloat = 0

    var body: some View {
        GeometryReader { proxy in
            let maxBodyHeight = max(280, proxy.size.height * 0.62)
            let sheetScrollBody = VStack(alignment: .leading, spacing: 14) {
                bodyContent()
            }
            .padding(.horizontal, 20)
            .padding(.vertical, 18)

            ZStack(alignment: .bottom) {
                Color(hex: 0x1F1610).opacity(0.48)
                    .ignoresSafeArea()
                    .onTapGesture(perform: onDismiss)

                VStack(spacing: 0) {
                    VStack(spacing: 12) {
                        Capsule()
                            .fill(WordwayColors.borderTonal)
                            .frame(width: 42, height: 4.5)

                        HStack(spacing: 12) {
                            if badgePose != nil || badgeIcon != nil {
                                ZStack {
                                    Circle()
                                        .fill(WordwayColors.surfaceElevated)
                                        .frame(width: 46, height: 46)
                                        .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 1.5))
                                    if let pose = badgePose {
                                        WordwayMascotView(pose: pose, height: 34, animated: false, showShadow: false)
                                    } else if let icon = badgeIcon {
                                        WordwayIcon(glyph: icon, tint: badgeTint, size: 22, filled: true)
                                    }
                                }
                            }

                            VStack(alignment: .leading, spacing: 2) {
                                Text(title)
                                    .font(WordwayFonts.headlineSmall)
                                    .foregroundColor(WordwayColors.inkPrimary)
                                    .lineLimit(2)
                                if let subtitle, !subtitle.isEmpty {
                                    Text(subtitle)
                                        .font(WordwayFonts.bodySmall)
                                        .foregroundColor(WordwayColors.inkSecondary)
                                        .lineLimit(2)
                                }
                            }
                            .frame(maxWidth: .infinity, alignment: .leading)

                            WordwaySheetCloseButton(action: onDismiss)
                        }
                    }
                    .padding(.horizontal, 18)
                    .padding(.top, 10)
                    .padding(.bottom, 14)
                    .background(headerTint)
                    .gesture(
                        DragGesture()
                            .onChanged { value in
                                dragOffset = max(0, value.translation.height)
                            }
                            .onEnded { value in
                                if value.translation.height > 110 || value.predictedEndTranslation.height > 200 {
                                    onDismiss()
                                } else {
                                    withAnimation(.spring(response: 0.32, dampingFraction: 0.78)) {
                                        dragOffset = 0
                                    }
                                }
                            }
                    )

                    WordwayDivider()

                    ViewThatFits(in: .vertical) {
                        sheetScrollBody
                        ScrollView {
                            sheetScrollBody
                        }
                        .frame(maxHeight: maxBodyHeight)
                    }

                    footerContent()
                        .padding(.bottom, 12)
                }
                .frame(maxHeight: max(380, proxy.size.height * 0.86), alignment: .bottom)
                .background(WordwayColors.surfaceElevated)
                .clipShape(
                    UnevenRoundedRectangle(
                        topLeadingRadius: 32,
                        bottomLeadingRadius: 0,
                        bottomTrailingRadius: 0,
                        topTrailingRadius: 32,
                        style: .continuous
                    )
                )
                .overlay(
                    UnevenRoundedRectangle(
                        topLeadingRadius: 32,
                        bottomLeadingRadius: 0,
                        bottomTrailingRadius: 0,
                        topTrailingRadius: 32,
                        style: .continuous
                    )
                    .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
                )
                .background(
                    WordwayColors.surfaceElevated
                        .ignoresSafeArea(edges: .bottom)
                        .padding(.top, 32)
                )
                .offset(y: dragOffset)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottom)
        }
        .transition(.move(edge: .bottom).combined(with: .opacity))
    }
}

/// Pattern B: Storybook Floating Dialog for short confirmations & decisions (emblem header band,
/// circular close button, optional highlight pill, balanced horizontal tactile actions).
struct WordwayDialogOverlay: View {
    let title: String
    let message: String
    let confirmText: String
    var confirmTone: WordwayButtonTone = .burntOrange
    var dismissText: String? = "Hủy"
    var secondaryActionText: String? = nil
    var onSecondaryAction: (() -> Void)? = nil
    var badgeIcon: WordwayIconGlyph? = nil
    var badgePose: WordwayMascotPose? = nil
    var headerTint: Color = WordwayColors.heroPeachBg
    var badgeTint: Color = WordwayColors.actionOrangePrimary
    var highlightNote: String? = nil
    let onConfirm: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        ZStack {
            WordwayColors.cameraDark.opacity(0.52)
                .ignoresSafeArea()
                .onTapGesture(perform: onDismiss)

            let cardShape = RoundedRectangle(cornerRadius: 28, style: .continuous)
            VStack(spacing: 0) {
                ZStack(alignment: .topTrailing) {
                    VStack(spacing: 10) {
                        if badgePose != nil || badgeIcon != nil {
                            ZStack {
                                Circle()
                                    .fill(WordwayColors.surfaceElevated)
                                    .frame(width: 58, height: 58)
                                    .overlay(Circle().stroke(WordwayColors.borderTonal, lineWidth: 2))
                                if let pose = badgePose {
                                    WordwayMascotView(pose: pose, height: 44, animated: false, showShadow: false)
                                } else if let icon = badgeIcon {
                                    WordwayIcon(glyph: icon, tint: badgeTint, size: 26, filled: true)
                                }
                            }
                        }
                        Text(title)
                            .font(WordwayFonts.headlineSmall)
                            .foregroundColor(WordwayColors.inkPrimary)
                            .multilineTextAlignment(.center)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 8)
                    .padding(.horizontal, 20)

                    WordwaySheetCloseButton(action: onDismiss)
                }
                .padding(.horizontal, 18)
                .padding(.vertical, 18)
                .background(headerTint)

                WordwayDivider()

                VStack(alignment: .leading, spacing: 14) {
                    Text(message)
                        .font(WordwayFonts.bodyMedium)
                        .foregroundColor(WordwayColors.inkSecondary)

                    if let note = highlightNote, !note.isEmpty {
                        HStack(spacing: 8) {
                            WordwayIcon(glyph: .check, tint: WordwayColors.actionGreenPrimary, size: 16)
                            Text(note)
                                .font(WordwayFonts.labelChip)
                                .foregroundColor(WordwayColors.pamGoodInk)
                        }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 10)
                        .background(WordwayColors.heroMintBg)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 14, style: .continuous)
                                .stroke(WordwayColors.actionGreenPrimary.opacity(0.35), lineWidth: 1)
                        )
                    }

                    if let secondaryText = secondaryActionText, let onSecondary = onSecondaryAction {
                        VStack(spacing: 8) {
                            WordwayPrimaryButton(text: confirmText, tone: confirmTone, compact: true, action: onConfirm)
                            WordwaySecondaryButton(text: secondaryText, compact: true, action: onSecondary)
                            if let dismissText, !dismissText.isEmpty {
                                WordwayGhostButton(text: dismissText, action: onDismiss)
                                    .frame(maxWidth: .infinity)
                            }
                        }
                        .padding(.top, 2)
                    } else if let dismissText, !dismissText.isEmpty {
                        let useHorizontal = confirmText.count <= 18 && dismissText.count <= 18
                        if useHorizontal {
                            HStack(spacing: 10) {
                                WordwaySecondaryButton(text: dismissText, compact: true, action: onDismiss)
                                WordwayPrimaryButton(text: confirmText, tone: confirmTone, compact: true, action: onConfirm)
                            }
                            .padding(.top, 2)
                        } else {
                            VStack(spacing: 8) {
                                WordwayPrimaryButton(text: confirmText, tone: confirmTone, compact: true, action: onConfirm)
                                WordwaySecondaryButton(text: dismissText, compact: true, action: onDismiss)
                            }
                            .padding(.top, 2)
                        }
                    } else {
                        WordwayPrimaryButton(text: confirmText, tone: confirmTone, compact: true, action: onConfirm)
                            .padding(.top, 2)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 18)
            }
            .background(WordwayColors.surfaceElevated)
            .clipShape(cardShape)
            .overlay(cardShape.stroke(WordwayColors.borderCrisp, lineWidth: 2))
            .background(cardShape.fill(WordwayColors.lipNeutral).offset(y: 5))
            .padding(.bottom, 5)
            .padding(.horizontal, 22)
        }
        .transition(.opacity.combined(with: .scale(scale: 0.94)))
    }
}

/// Bespoke Wordway dialog for `ModelPacks` prompts (Wi-Fi cellular confirmation & low storage),
/// replacing stock SwiftUI alerts across Camera onboarding and Settings.
struct WordwayPackPromptDialog: View {
    let prompt: PackPrompt
    let onAllowCellularAndRetry: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        switch onEnum(of: prompt) {
        case .wifiRequired(let wifi):
            WordwayDialogOverlay(
                title: "Cần kết nối Wi-Fi",
                message: wifi.messageVi,
                confirmText: "Tải bằng 4G/5G",
                confirmTone: .burntOrange,
                dismissText: "Để sau",
                badgeIcon: .refresh,
                headerTint: WordwayColors.heroPeachBg,
                onConfirm: onAllowCellularAndRetry,
                onDismiss: onDismiss
            )
        case .insufficientStorage(let storage):
            WordwayDialogOverlay(
                title: "Không đủ bộ nhớ trống",
                message: storage.messageVi,
                confirmText: "Đã hiểu",
                confirmTone: .tangerine,
                dismissText: nil,
                badgeIcon: .settings,
                headerTint: WordwayColors.dangerSoft,
                badgeTint: WordwayColors.dangerInk,
                onConfirm: onDismiss,
                onDismiss: onDismiss
            )
        }
    }
}

/// Shared Cloud AI disclosure dialog before enabling Cloud `ProcessingMode`
/// across Ask and Settings, mirroring Android's `WordwayCloudConsentDialog`.
struct WordwayCloudConsentDialog: View {
    let onConfirm: () -> Void
    let onDismiss: () -> Void

    var body: some View {
        WordwayDialogOverlay(
            title: "Bật AI đám mây?",
            message: "Ảnh nén và câu hỏi được gửi tạm để trả lời nhanh hơn, không lưu lại.",
            confirmText: "Đồng ý bật",
            confirmTone: .burntOrange,
            dismissText: "Giữ ngoại tuyến",
            headerTint: WordwayColors.heroPeachBg,
            highlightNote: "Xóa ngay sau khi xử lý · Đổi lại bất kỳ lúc nào",
            onConfirm: onConfirm,
            onDismiss: onDismiss
        )
    }
}

/// Tactile Crisp 60-30-10 card (zero blurry shadow; crisp 1.5pt outline + optional hard 3D lip).
struct WordwayCard<Content: View>: View {
    var cornerRadius: CGFloat = 22
    var padding: CGFloat = 16
    var background: Color = WordwayColors.surfaceElevated
    var borderColor: Color = WordwayColors.borderCrisp
    var showBottomLip: Bool = false
    var lipColor: Color = WordwayColors.lipNeutral
    var lipDepth: CGFloat = 4
    @ViewBuilder let content: () -> Content

    var body: some View {
        let cardBody = VStack(alignment: .leading, spacing: 12) {
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(padding)
        .background(background)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .stroke(borderColor, lineWidth: 1.5)
        )

        if showBottomLip {
            cardBody
                .background(
                    RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                        .fill(lipColor)
                        .offset(y: lipDepth)
                )
                .padding(.bottom, lipDepth)
        } else {
            cardBody
        }
    }
}

struct WordwayWordmark: View {
    var fontSize: CGFloat = 24
    var showRays: Bool = false
    var showOrangeEmblem: Bool = false

    var body: some View {
        HStack(spacing: 6) {
            if showOrangeEmblem {
                Canvas { ctx, size in
                    let w = size.width
                    let h = size.height
                    var leafL = Path()
                    leafL.move(to: CGPoint(x: w * 0.44, y: h * 0.34))
                    leafL.addQuadCurve(to: CGPoint(x: w * 0.16, y: h * 0.40), control: CGPoint(x: w * 0.06, y: h * 0.04))
                    leafL.addQuadCurve(to: CGPoint(x: w * 0.44, y: h * 0.34), control: CGPoint(x: w * 0.28, y: h * 0.48))
                    ctx.fill(leafL, with: .color(WordwayColors.brandGreen))

                    var leafR = Path()
                    leafR.move(to: CGPoint(x: w * 0.52, y: h * 0.32))
                    leafR.addQuadCurve(to: CGPoint(x: w * 0.82, y: h * 0.32), control: CGPoint(x: w * 0.84, y: h * 0.02))
                    leafR.addQuadCurve(to: CGPoint(x: w * 0.52, y: h * 0.32), control: CGPoint(x: w * 0.68, y: h * 0.42))
                    ctx.fill(leafR, with: .color(WordwayColors.actionGreenPrimary))

                    let r = w * 0.34
                    let rect = CGRect(x: w * 0.52 - r, y: h * 0.64 - r, width: r * 2, height: r * 2)
                    ctx.fill(Path(ellipseIn: rect), with: .color(WordwayColors.brandTangerine))
                }
                .frame(width: 26, height: 26)
            }

            HStack(spacing: 0) {
                Text("Word")
                    .font(.custom("Nunito-ExtraBold", size: fontSize, relativeTo: .title2))
                    .foregroundColor(WordwayColors.actionOrangePrimary)
                Text("way")
                    .font(.custom("Nunito-ExtraBold", size: fontSize, relativeTo: .title2))
                    .foregroundColor(WordwayColors.actionGreenPrimary)
            }

            if showRays {
                Canvas { ctx, size in
                    var rays = Path()
                    rays.move(to: CGPoint(x: size.width * 0.12, y: size.height * 0.46))
                    rays.addLine(to: CGPoint(x: size.width * 0.34, y: size.height * 0.08))
                    rays.move(to: CGPoint(x: size.width * 0.34, y: size.height * 0.64))
                    rays.addLine(to: CGPoint(x: size.width * 0.84, y: size.height * 0.30))
                    rays.move(to: CGPoint(x: size.width * 0.42, y: size.height * 0.84))
                    rays.addLine(to: CGPoint(x: size.width * 0.94, y: size.height * 0.78))
                    ctx.stroke(rays, with: .color(WordwayColors.brandTangerine), style: StrokeStyle(lineWidth: 3, lineCap: .round))
                }
                .frame(width: 22, height: 24)
                .offset(y: -6)
            }
        }
    }
}

struct WordwayPillTag: View {
    let text: String
    var icon: WordwayIconGlyph? = nil
    var background: Color = WordwayColors.surfaceTonal
    var foreground: Color = WordwayColors.actionOrangeInk
    var borderColor: Color? = WordwayColors.borderTonal

    var body: some View {
        HStack(spacing: 5) {
            if let icon {
                WordwayIcon(glyph: icon, tint: foreground, size: 14, filled: true)
            }
            Text(text)
                .font(WordwayFonts.labelChip)
                .monospacedDigit()
                .foregroundColor(foreground)
                .lineLimit(1)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .background(background)
        .clipShape(Capsule())
        .overlay(Capsule().stroke(borderColor ?? .clear, lineWidth: 1.5))
    }
}

struct WordwayNoticeBanner: View {
    let text: String
    var isError: Bool = false
    var actionLabel: String? = nil
    var onAction: (() -> Void)? = nil

    var body: some View {
        let bg = isError ? WordwayColors.dangerSoft : WordwayColors.actionGreenSoft
        let ink = isError ? WordwayColors.dangerInk : WordwayColors.pamGoodInk
        HStack(spacing: 10) {
            Text(text)
                .font(WordwayFonts.bodySmall)
                .foregroundColor(WordwayColors.inkPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
            if let actionLabel, let onAction {
                Button(action: onAction) {
                    Text(actionLabel)
                        .font(WordwayFonts.labelChip)
                        .foregroundColor(ink)
                        .padding(.horizontal, 12)
                        .padding(.vertical, 7)
                        .background(WordwayColors.surfaceElevated)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .stroke(ink.opacity(0.35), lineWidth: 1.5)
                        )
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .background(bg)
        .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 16, style: .continuous)
                .stroke(ink.opacity(0.28), lineWidth: 1.5)
        )
    }
}

struct WordwayMascotBadge: View {
    var size: CGFloat = 60

    var body: some View {
        ZStack {
            Circle()
                .fill(WordwayColors.surfaceTonal)
                .frame(width: size * 0.94, height: size * 0.94)
            RoundedRectangle(cornerRadius: size * 0.3, style: .continuous)
                .fill(WordwayColors.surfaceElevated)
                .frame(width: size * 0.6, height: size * 0.62)
                .overlay(
                    RoundedRectangle(cornerRadius: size * 0.3, style: .continuous)
                        .stroke(WordwayColors.inkPrimary.opacity(0.22), lineWidth: 1.5)
                )
            VStack(spacing: size * 0.08) {
                HStack(spacing: size * 0.14) {
                    Circle().fill(WordwayColors.inkPrimary).frame(width: size * 0.07, height: size * 0.07)
                    Circle().fill(WordwayColors.inkPrimary).frame(width: size * 0.07, height: size * 0.07)
                }
                RoundedRectangle(cornerRadius: size * 0.08, style: .continuous)
                    .fill(WordwayColors.actionGreenPrimary)
                    .frame(width: size * 0.48, height: size * 0.24)
                    .overlay(Rectangle().fill(WordwayColors.surfaceElevated).frame(width: 1.5, height: size * 0.2))
            }
            .offset(y: size * 0.06)
        }
        .frame(width: size, height: size)
    }
}

#if canImport(UIKit)
/// Bounded memory cache + off-main-thread file decoder for local Card photos & ObjectStickers.
final class IosAsyncImageCache {
    static let shared = IosAsyncImageCache()

    private let cache: NSCache<NSString, UIImage> = {
        let c = NSCache<NSString, UIImage>()
        c.countLimit = 64
        c.totalCostLimit = 48 * 1024 * 1024
        return c
    }()

    private init() {}

    static func resolveLocalPath(uriString: String?) -> String? {
        guard let raw = uriString?.trimmingCharacters(in: .whitespacesAndNewlines),
              !raw.isEmpty else {
            return nil
        }
        let lower = raw.lowercased()
        guard !lower.hasPrefix("demo://"),
              !lower.hasPrefix("http://"),
              !lower.hasPrefix("https://") else {
            return nil
        }
        if let url = URL(string: raw), url.isFileURL {
            return url.path
        }
        return raw
    }

    func cachedImage(uriString: String?) -> UIImage? {
        guard let path = Self.resolveLocalPath(uriString: uriString) else { return nil }
        return cache.object(forKey: path as NSString)
    }

    /// Synchronously pre-populates the bounded memory cache so freshly captured or selected
    /// local photos hit Frame 0 immediately with zero dark-placeholder flash (`ADR-0014`).
    func store(image: UIImage, uriString: String?) {
        guard let path = Self.resolveLocalPath(uriString: uriString) else { return }
        let prepared = image.preparingForDisplay() ?? image
        let cost = Int(prepared.size.width * prepared.size.height * prepared.scale * prepared.scale * 4)
        cache.setObject(prepared, forKey: path as NSString, cost: max(1, cost))
    }

    func loadImage(uriString: String?) async -> UIImage? {
        guard let path = Self.resolveLocalPath(uriString: uriString) else { return nil }
        if let cached = cache.object(forKey: path as NSString) {
            return cached
        }
        let decoded: UIImage? = await Task.detached(priority: .userInitiated) {
            guard FileManager.default.fileExists(atPath: path),
                  let image = UIImage(contentsOfFile: path) else {
                return nil
            }
            return image.preparingForDisplay() ?? image
        }.value
        if let decoded {
            let cost = Int(decoded.size.width * decoded.size.height * decoded.scale * decoded.scale * 4)
            cache.setObject(decoded, forKey: path as NSString, cost: max(1, cost))
        }
        return decoded
    }
}
#endif

struct WordwayPhotoVisual: View {
    let photoUri: String?
    let label: String
    var height: CGFloat = 120
    var cornerRadius: CGFloat = 14
    var background: Color = WordwayColors.surfaceTonal
    var withBottomScrim: Bool = false

    #if canImport(UIKit)
    @State private var loadedLocalImage: UIImage? = nil
    @State private var loadedLocalUri: String? = nil
    #endif

    private var isStarterVirtualUri: Bool {
        photoUri?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().hasPrefix("demo://") == true
    }

    private var isStickerUri: Bool {
        IosMagicTouchStickerProcessor.isStickerPhotoUri(photoUri)
    }

    /// Strict HTTPS-only remote photo URL parser (cleartext `http://` is rejected).
    private var remoteImageUrl: URL? {
        guard let raw = photoUri?.trimmingCharacters(in: .whitespacesAndNewlines),
              raw.lowercased().hasPrefix("https://"),
              let url = URL(string: raw),
              url.scheme?.lowercased() == "https",
              let host = url.host,
              !host.isEmpty else {
            return nil
        }
        return url
    }

    private var monogramInitial: String {
        WordwayUiTextFormatters.shared.monogramInitialFor(label: label)
    }

    @ViewBuilder
    private var placeholderVisual: some View {
        let badgeDiameter = min(84, max(36, height * 0.58))
        let fontSize = min(40, max(20, badgeDiameter * 0.56))
        ZStack {
            LinearGradient(
                colors: [WordwayColors.heroPeachBg, WordwayColors.surfaceTonal],
                startPoint: .topLeading,
                endPoint: .bottomTrailing
            )
            Circle()
                .fill(WordwayColors.surfaceWarmActive.opacity(0.68))
                .frame(width: badgeDiameter, height: badgeDiameter)
                .overlay(
                    Circle()
                        .stroke(WordwayColors.borderTonal, lineWidth: 1.2)
                )
                .overlay(
                    Text(monogramInitial)
                        .font(.custom("Nunito-ExtraBold", size: fontSize))
                        .foregroundColor(WordwayColors.actionOrangeInk)
                )
                .offset(y: withBottomScrim ? -height * 0.10 : 0)
        }
        .accessibilityHidden(true)
    }

    var body: some View {
        ZStack {
            (isStarterVirtualUri || isStickerUri) ? WordwayColors.heroPeachBg : background
            if let url = remoteImageUrl {
                AsyncImage(url: url) { phase in
                    if let image = phase.image {
                        image
                            .resizable()
                            .scaledToFill()
                            .frame(maxWidth: .infinity)
                            .frame(height: height)
                            .clipped()
                    } else {
                        placeholderVisual
                    }
                }
            } else {
                #if canImport(UIKit)
                if let img = IosAsyncImageCache.shared.cachedImage(uriString: photoUri)
                    ?? (loadedLocalUri == photoUri ? loadedLocalImage : nil) {
                    if isStickerUri {
                        Image(uiImage: img)
                            .resizable()
                            .scaledToFit()
                            .padding(6)
                            .frame(maxWidth: .infinity)
                            .frame(height: height)
                    } else {
                        Image(uiImage: img)
                            .resizable()
                            .scaledToFill()
                            .frame(maxWidth: .infinity)
                            .frame(height: height)
                            .clipped()
                    }
                } else {
                    placeholderVisual
                }
                #else
                placeholderVisual
                #endif
            }

            if withBottomScrim {
                LinearGradient(
                    stops: [
                        .init(color: .clear, location: 0.0),
                        .init(color: .clear, location: 0.45),
                        .init(color: WordwayColors.cameraDark.opacity(0.78), location: 1.0)
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
            }
        }
        .frame(maxWidth: .infinity)
        .frame(height: height)
        .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .stroke(WordwayColors.borderCrisp, lineWidth: 1.5)
        )
        #if canImport(UIKit)
        .task(id: photoUri) {
            guard remoteImageUrl == nil else {
                loadedLocalImage = nil
                loadedLocalUri = nil
                return
            }
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: photoUri) {
                loadedLocalImage = cached
                loadedLocalUri = photoUri
                return
            }
            let decoded = await IosAsyncImageCache.shared.loadImage(uriString: photoUri)
            loadedLocalImage = decoded
            loadedLocalUri = photoUri
        }
        #endif
    }
}

private struct WordwayHeroCameraButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.94 : 1.0)
            .offset(y: configuration.isPressed ? 2.0 : 0)
            .animation(.spring(response: 0.22, dampingFraction: 0.62), value: configuration.isPressed)
    }
}

/// Docked edge-to-edge bottom navigation bar with an elevated 54×54pt 3D burnt-orange `Chụp`
/// focal hero button protruding above the 2pt top divider across both 5-tab
/// (`Trang chủ · Học tập · [CHỤP] · Moments · Cài đặt`) and 4-tab (`enableMoments == false`)
/// layouts (`ADR-0011`, `ADR-0012`, `ADR-0013`). All 5 labels share one exact baseline.
struct WordwayBottomTabBar: View {
    @Binding var activeTab: WordwayNavTab
    let dueReviewCount: Int
    var enableMoments: Bool = true
    var isDarkStage: Bool = false

    private let labelRowHeight: CGFloat = 14
    private let labelBottomInset: CGFloat = 9

    private var visibleTabs: [WordwayNavTab] {
        if enableMoments {
            return [.home, .learn, .camera, .moments, .settings]
        }
        return [.home, .learn, .camera, .settings]
    }

    var body: some View {
        let barBackground = isDarkStage
            ? Color(red: 0.08, green: 0.06, blue: 0.05).opacity(0.92)
            : WordwayColors.surfaceElevated
        let topDividerColor = isDarkStage
            ? Color.white.opacity(0.14)
            : WordwayColors.borderCrisp

        ZStack(alignment: .bottom) {
            // Sleek 64pt docked bar surface + 2pt top divider (leaves upper headroom for Chụp protrusion)
            VStack(spacing: 0) {
                Rectangle()
                    .fill(topDividerColor)
                    .frame(height: 2)
                Color.clear
                    .frame(height: 62)
            }
            .frame(maxWidth: .infinity)
            .background(barBackground.ignoresSafeArea(edges: .bottom))

            // Interactive tab row (total height 82pt so protruding 54×54pt Chụp hero stays 100% hit-testable)
            HStack(alignment: .bottom, spacing: 4) {
                ForEach(visibleTabs) { tab in
                    if tab == .camera {
                        cameraHeroTabButton(isSelected: activeTab == .camera)
                    } else {
                        standardTabButton(for: tab, isSelected: activeTab == tab)
                    }
                }
            }
            .padding(.horizontal, 6)
            .frame(height: 82, alignment: .bottom)
        }
        .frame(maxWidth: .infinity)
        // Fixed 14pt label rows + 64pt bar geometry: cap Dynamic Type so labels never clip or overlap.
        .dynamicTypeSize(...DynamicTypeSize.large)
    }

    @ViewBuilder
    private func cameraHeroTabButton(isSelected: Bool) -> some View {
        let ringColor: Color = isDarkStage
            ? Color.white.opacity(isSelected ? 0.94 : 0.72)
            : WordwayColors.surfaceElevated
        let labelColor: Color = {
            if isDarkStage {
                return isSelected ? WordwayColors.brandTangerine : Color.white.opacity(0.92)
            }
            return isSelected ? WordwayColors.actionOrangePrimary : WordwayColors.inkPrimary
        }()

        Button {
            WordwayHaptics.impact(.medium)
            withAnimation(.spring(response: 0.24, dampingFraction: 0.64)) {
                activeTab = .camera
            }
        } label: {
            VStack(spacing: 2.5) {
                ZStack {
                    // Subtle warm glow halo behind the elevated hero button
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .fill(WordwayColors.brandTangerine.opacity(isSelected ? 0.36 : 0.22))
                        .frame(width: 58, height: 58)
                        .blur(radius: 7)

                    // Tactile 3D bottom lip
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(WordwayColors.actionOrangeLip)
                        .frame(width: 54, height: 54)
                        .offset(y: 3.5)

                    // Main 54×54pt burnt-orange gradient button face
                    RoundedRectangle(cornerRadius: 20, style: .continuous)
                        .fill(
                            LinearGradient(
                                colors: [
                                    WordwayColors.brandTangerine,
                                    WordwayColors.actionOrangePrimary,
                                ],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                        .frame(width: 54, height: 54)
                        .overlay(
                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                .stroke(ringColor, lineWidth: 2.5)
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 20, style: .continuous)
                                .stroke(
                                    isSelected ? WordwayColors.brandTangerineBorder : Color.clear,
                                    lineWidth: 1
                                )
                                .padding(-1.5)
                        )

                    WordwayIcon(
                        glyph: .camera,
                        tint: WordwayColors.inkOnDark,
                        size: 28,
                        strokeWidth: 2.4
                    )
                }
                .frame(width: 54, height: 57)
                .scaleEffect(isSelected ? 1.04 : 1.0)
                .animation(.spring(response: 0.24, dampingFraction: 0.64), value: isSelected)

                Text(WordwayNavTab.camera.shortLabel)
                    .font(.custom("Nunito-ExtraBold", size: 11, relativeTo: .caption2))
                    .foregroundColor(labelColor)
                    .lineLimit(1)
                    .frame(height: labelRowHeight)
            }
            .padding(.bottom, labelBottomInset)
            .frame(maxWidth: .infinity)
            .frame(height: 82, alignment: .bottom)
            .contentShape(Rectangle())
        }
        .buttonStyle(WordwayHeroCameraButtonStyle())
        .accessibilityLabel(WordwayNavTab.camera.shortLabel)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    @ViewBuilder
    private func standardTabButton(for tab: WordwayNavTab, isSelected: Bool) -> some View {
        let labelColor: Color = {
            if isDarkStage {
                return isSelected ? WordwayColors.brandTangerine : Color.white.opacity(0.74)
            }
            return isSelected ? WordwayColors.actionOrangeInk : WordwayColors.inkSecondary
        }()
        let activeTileFill: Color = isDarkStage
            ? WordwayColors.brandTangerine.opacity(0.18)
            : WordwayColors.surfaceWarmActive
        let activeTileBorder: Color = isDarkStage
            ? WordwayColors.brandTangerine.opacity(0.88)
            : WordwayColors.actionOrangePrimary

        Button {
            WordwayHaptics.selection()
            withAnimation(.spring(response: 0.24, dampingFraction: 0.64)) {
                activeTab = tab
            }
        } label: {
            VStack(spacing: 3) {
                Spacer(minLength: 0)
                ZStack(alignment: .topTrailing) {
                    tabMultiToneIcon(for: tab, selected: isSelected)
                        .scaleEffect(isSelected ? 1.07 : 1.0)
                        .animation(.spring(response: 0.24, dampingFraction: 0.60), value: isSelected)

                    if tab == .learn && dueReviewCount > 0 {
                        Circle()
                            .fill(WordwayColors.actionGreenPrimary)
                            .frame(width: 9, height: 9)
                            .overlay(
                                Circle().stroke(
                                    isDarkStage ? WordwayColors.cameraDark : WordwayColors.surfaceElevated,
                                    lineWidth: 1.5
                                )
                            )
                            .offset(x: 4, y: -2)
                    }
                }
                .frame(height: 26)
                Text(tab.shortLabel)
                    .font(.custom("Nunito-Bold", size: 11, relativeTo: .caption2))
                    .foregroundColor(labelColor)
                    .lineLimit(1)
                    .frame(height: labelRowHeight)
            }
            .padding(.bottom, 3)
            .frame(maxWidth: .infinity)
            .frame(height: 52)
            .background(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .fill(isSelected ? activeTileFill : Color.clear)
            )
            .overlay(
                RoundedRectangle(cornerRadius: 14, style: .continuous)
                    .stroke(isSelected ? activeTileBorder : Color.clear, lineWidth: 1.8)
            )
            .padding(.bottom, labelBottomInset - 3)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tab.shortLabel)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    @ViewBuilder
    private func tabMultiToneIcon(for tab: WordwayNavTab, selected: Bool) -> some View {
        switch tab {
        case .home:
            WordwayTabHomeIcon(selected: selected, isDarkStage: isDarkStage, size: 25)
        case .learn:
            WordwayTabReviewIcon(selected: selected, isDarkStage: isDarkStage, size: 25)
        case .camera:
            WordwayTabCameraIcon(selected: selected, isDarkStage: isDarkStage, size: 25)
        case .moments:
            WordwayTabMomentsIcon(selected: selected, isDarkStage: isDarkStage, size: 25)
        case .settings:
            WordwayTabSettingsIcon(selected: selected, isDarkStage: isDarkStage, size: 25)
        }
    }
}

/// Flow-wrapping row layout for compact metadata tag chips without clipping.
struct WordwayWrapLayout: Layout {
    var horizontalSpacing: CGFloat = 6
    var verticalSpacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        var rowWidth: CGFloat = 0
        var rowHeight: CGFloat = 0
        var totalHeight: CGFloat = 0
        var maxRowWidth: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if rowWidth > 0 && rowWidth + horizontalSpacing + size.width > maxWidth {
                totalHeight += rowHeight + verticalSpacing
                maxRowWidth = max(maxRowWidth, rowWidth)
                rowWidth = size.width
                rowHeight = size.height
            } else {
                rowWidth = rowWidth == 0 ? size.width : rowWidth + horizontalSpacing + size.width
                rowHeight = max(rowHeight, size.height)
            }
        }
        maxRowWidth = max(maxRowWidth, rowWidth)
        totalHeight += rowHeight
        return CGSize(width: maxRowWidth, height: totalHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var cursorX = bounds.minX
        var cursorY = bounds.minY
        var rowHeight: CGFloat = 0

        for subview in subviews {
            let size = subview.sizeThatFits(.unspecified)
            if cursorX > bounds.minX && cursorX + size.width > bounds.maxX {
                cursorX = bounds.minX
                cursorY += rowHeight + verticalSpacing
                rowHeight = 0
            }
            subview.place(
                at: CGPoint(x: cursorX, y: cursorY),
                proposal: ProposedViewSize(width: size.width, height: size.height)
            )
            cursorX += size.width + horizontalSpacing
            rowHeight = max(rowHeight, size.height)
        }
    }
}

/// Full-screen photo lightbox for inspecting a Card's Photo or ObjectSticker from Card Detail (ADR-0012).
struct WordwayPhotoZoomLightbox: View {
    let photoUri: String
    let label: String
    let onDismiss: () -> Void

    #if canImport(UIKit)
    @State private var loadedLocalImage: UIImage? = nil
    @State private var loadedLocalUri: String? = nil
    #endif

    private var remoteImageUrl: URL? {
        let trimmed = photoUri.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.lowercased().hasPrefix("https://"),
              let url = URL(string: trimmed),
              url.scheme?.lowercased() == "https",
              let host = url.host,
              !host.isEmpty else {
            return nil
        }
        return url
    }

    var body: some View {
        ZStack {
            Color.black.opacity(0.92)
                .ignoresSafeArea()
                .onTapGesture(perform: onDismiss)

            VStack(spacing: 16) {
                HStack {
                    Spacer()
                    Button(action: onDismiss) {
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 17)
                            .frame(width: 44, height: 44)
                            .background(Color.white.opacity(0.16))
                            .clipShape(Circle())
                            .overlay(Circle().stroke(Color.white.opacity(0.28), lineWidth: 1.5))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Đóng xem ảnh phóng to")
                }
                .padding(.horizontal, 18)
                .padding(.top, 12)

                Spacer()

                Group {
                    if let url = remoteImageUrl {
                        AsyncImage(url: url) { phase in
                            if let image = phase.image {
                                image
                                    .resizable()
                                    .scaledToFit()
                                    .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                            } else {
                                WordwayPhotoVisual(photoUri: photoUri, label: label, height: 280, cornerRadius: 24)
                            }
                        }
                    } else {
                        #if canImport(UIKit)
                        if let img = IosAsyncImageCache.shared.cachedImage(uriString: photoUri)
                            ?? (loadedLocalUri == photoUri ? loadedLocalImage : nil) {
                            Image(uiImage: img)
                                .resizable()
                                .scaledToFit()
                                .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                        } else {
                            WordwayPhotoVisual(photoUri: photoUri, label: label, height: 280, cornerRadius: 24)
                        }
                        #else
                        WordwayPhotoVisual(photoUri: photoUri, label: label, height: 280, cornerRadius: 24)
                        #endif
                    }
                }
                .padding(.horizontal, 20)
                .onTapGesture(perform: onDismiss)

                Spacer()

                if !label.isEmpty {
                    Text(label)
                        .font(WordwayFonts.titleMedium)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .padding(.horizontal, 18)
                        .padding(.vertical, 10)
                        .background(WordwayColors.cameraGlass)
                        .clipShape(Capsule())
                        .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.2))
                        .padding(.bottom, 28)
                }
            }
        }
        .transition(.opacity)
        #if canImport(UIKit)
        .task(id: photoUri) {
            guard remoteImageUrl == nil else {
                loadedLocalImage = nil
                loadedLocalUri = nil
                return
            }
            if let cached = IosAsyncImageCache.shared.cachedImage(uriString: photoUri) {
                loadedLocalImage = cached
                loadedLocalUri = photoUri
                return
            }
            let decoded = await IosAsyncImageCache.shared.loadImage(uriString: photoUri)
            loadedLocalImage = decoded
            loadedLocalUri = photoUri
        }
        #endif
    }
}

/// Lightweight 3D Fibonacci dotted-sphere particle thinking orb + centered live `ThinkingStage`
/// overlay (`ADR-0013`, `ADR-0014`). Projects ~144 warm-palette particles back-to-front via
/// `IosFibonacciSphereProjector` using shader-free two-pass flat alpha glow discs + pinpoint cores
/// (zero per-dot `Gradient` allocations at 60–120 Hz), honoring Reduce Motion and scene-phase pausing.
struct WordwayThinkingSphereOverlay: View {
    let stage: ThinkingStage
    let hasPhoto: Bool
    let detectedObject: DetectedObjectPreview?
    let onCancel: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    private static let spherePoints: [IosSphereUnitPoint] =
        IosFibonacciSphereProjector.unitPoints(count: IosFibonacciSphereProjector.defaultPointCount)

    private static let ambientAuraGradient = Gradient(colors: [
        Color(hex: 0xF59E0B).opacity(0.16),
        Color(hex: 0xEA580C).opacity(0.07),
        Color.clear,
    ])

    private static let paletteStops: [(r: Double, g: Double, b: Double)] = [
        (234.0 / 255.0, 88.0 / 255.0, 12.0 / 255.0),   // #EA580C
        (245.0 / 255.0, 158.0 / 255.0, 11.0 / 255.0),  // #F59E0B
        (16.0 / 255.0, 185.0 / 255.0, 129.0 / 255.0),  // #10B981
        (244.0 / 255.0, 63.0 / 255.0, 94.0 / 255.0),   // #F43F5E
    ]

    private static let paletteLutSize: Int = 64

    private static let paletteLut: [Color] = (0..<paletteLutSize).map { idx in
        let phase = Double(idx) / Double(paletteLutSize)
        let scaled = phase * Double(paletteStops.count)
        let idx0 = Int(floor(scaled)) % paletteStops.count
        let idx1 = (idx0 + 1) % paletteStops.count
        let frac = scaled - floor(scaled)
        let c0 = paletteStops[idx0]
        let c1 = paletteStops[idx1]
        return Color(
            .sRGB,
            red: c0.r + (c1.r - c0.r) * frac,
            green: c0.g + (c1.g - c0.g) * frac,
            blue: c0.b + (c1.b - c0.b) * frac,
            opacity: 1.0
        )
    }

    private static func paletteColor(at phase: Double) -> Color {
        let wrapped = phase - floor(phase)
        let idx = Int(wrapped * Double(paletteLutSize)) & (paletteLutSize - 1)
        return paletteLut[idx]
    }

    var body: some View {
        let statusLine = WordwayDisplayLabels.shared.thinkingStageLabelVi(
            stage: stage,
            hasPhoto: hasPhoto,
            detectedTerm: detectedObject?.term
        )
        let shouldAnimate = !reduceMotion && scenePhase == .active

        ZStack {
            // Soft dark scrim over frozen camera frame
            Color(red: 0.07, green: 0.055, blue: 0.043)
                .opacity(0.70)
                .ignoresSafeArea()

            VStack(spacing: 0) {
                Spacer()

                VStack(spacing: 18) {
                    TimelineView(.animation(paused: !shouldAnimate)) { timeline in
                        let elapsed = shouldAnimate ? timeline.date.timeIntervalSinceReferenceDate : 0.0

                        Canvas { context, size in
                            let cx = Double(size.width) * 0.5
                            let cy = Double(size.height) * 0.5
                            let sphereRadius = min(Double(size.width), Double(size.height)) * 0.388

                            // Single outer ambient glow layer outside the per-dot loop
                            let auraRadius = sphereRadius * 1.38
                            let auraRect = CGRect(
                                x: cx - auraRadius,
                                y: cy - auraRadius,
                                width: auraRadius * 2.0,
                                height: auraRadius * 2.0
                            )
                            context.fill(
                                Path(ellipseIn: auraRect),
                                with: .radialGradient(
                                    Self.ambientAuraGradient,
                                    center: CGPoint(x: cx, y: cy),
                                    startRadius: 4,
                                    endRadius: auraRadius
                                )
                            )

                            let projectedDots = IosFibonacciSphereProjector.project(
                                unitPoints: Self.spherePoints,
                                centerX: cx,
                                centerY: cy,
                                sphereRadius: sphereRadius,
                                elapsedSeconds: elapsed,
                                animateMotion: shouldAnimate
                            )

                            for dot in projectedDots {
                                let baseColor = Self.paletteColor(at: dot.colorPhase)

                                // Pass 1: shader-free soft flat alpha halo disc on front hemisphere
                                if dot.depth > 0.45 {
                                    let frontFactor = (dot.depth - 0.45) / 0.55
                                    let haloOpacity = min(0.18, dot.alpha * frontFactor * 0.18)
                                    let haloRadius = dot.radius * 1.95
                                    let haloRect = CGRect(
                                        x: dot.x - haloRadius,
                                        y: dot.y - haloRadius,
                                        width: haloRadius * 2.0,
                                        height: haloRadius * 2.0
                                    )
                                    context.fill(
                                        Path(ellipseIn: haloRect),
                                        with: .color(baseColor.opacity(haloOpacity))
                                    )
                                }

                                // Pass 2: luminous pinpoint core
                                let coreRect = CGRect(
                                    x: dot.x - dot.radius,
                                    y: dot.y - dot.radius,
                                    width: dot.radius * 2.0,
                                    height: dot.radius * 2.0
                                )
                                context.fill(
                                    Path(ellipseIn: coreRect),
                                    with: .color(baseColor.opacity(dot.alpha))
                                )

                                // Subtle front specular pinpoint
                                if dot.depth > 0.70 {
                                    let glintRadius = dot.radius * 0.36
                                    let glintRect = CGRect(
                                        x: dot.x - glintRadius,
                                        y: dot.y - glintRadius,
                                        width: glintRadius * 2.0,
                                        height: glintRadius * 2.0
                                    )
                                    context.fill(
                                        Path(ellipseIn: glintRect),
                                        with: .color(Color.white.opacity(dot.alpha * 0.72))
                                    )
                                }
                            }
                        }
                        .frame(width: 268, height: 268)
                        .allowsHitTesting(false)
                    }
                    .accessibilityHidden(true)

                    Text(statusLine)
                        .font(WordwayFonts.titleLarge)
                        .foregroundColor(WordwayColors.inkOnDark)
                        .multilineTextAlignment(.center)
                        .contentTransition(.opacity)
                        .animation(.easeInOut(duration: 0.24), value: statusLine)
                        .padding(.horizontal, 28)

                    if let detected = detectedObject,
                       !detected.senseVi.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        let phoneticPart = detected.phonetic?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                        let cueLine = phoneticPart.isEmpty
                            ? detected.senseVi
                            : "\(detected.senseVi) · \(phoneticPart)"
                        Text(cueLine)
                            .font(WordwayFonts.bodyMedium)
                            .foregroundColor(WordwayColors.inkOnDark.opacity(0.90))
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 16)
                            .padding(.vertical, 8)
                            .background(Color.white.opacity(0.12))
                            .clipShape(Capsule())
                            .overlay(Capsule().stroke(Color.white.opacity(0.22), lineWidth: 1))
                            .transition(.opacity.combined(with: .scale(scale: 0.96)))
                    }
                }
                .animation(.easeInOut(duration: 0.22), value: detectedObject?.term)

                Spacer()

                Button {
                    WordwayHaptics.selection()
                    onCancel()
                } label: {
                    HStack(spacing: 7) {
                        WordwayIcon(glyph: .close, tint: WordwayColors.inkOnDark, size: 14)
                        Text("Hủy")
                            .font(WordwayFonts.labelButton)
                            .foregroundColor(WordwayColors.inkOnDark)
                    }
                    .padding(.horizontal, 26)
                    .frame(minHeight: 44)
                    .background(WordwayColors.cameraGlass)
                    .clipShape(Capsule())
                    .overlay(Capsule().stroke(WordwayColors.cameraGlassStroke, lineWidth: 1.5))
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Hủy xử lý và quay lại")
                .padding(.bottom, 36)
            }
        }
    }
}
