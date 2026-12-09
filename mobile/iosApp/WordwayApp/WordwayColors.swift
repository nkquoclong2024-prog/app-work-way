import SwiftUI

/// Shared Storybook Tactile color tokens compiled into both `WordwayApp` and
/// `WordwayMomentWidgetExtension` (single source of truth matching `docs/design/wordway-ui-kit.md`).
enum WordwayColors {
    static let canvasCream = Color(hex: 0xFBF8F3)
    static let surfaceElevated = Color(hex: 0xFFFDF9)
    static let surfaceTonal = Color(hex: 0xFFF4E8)
    static let surfaceWarmActive = Color(hex: 0xFFE6CF)
    static let surfaceTrack = Color(hex: 0xF2E9DF)
    static let surfaceMuted = Color(hex: 0xF4ECE2)

    static let stackPeekMid = Color(hex: 0xF5EDE3)
    static let stackPeekBack = Color(hex: 0xEDE3D6)

    static let borderCrisp = Color(hex: 0xE5DDD2)
    static let borderTonal = Color(hex: 0xF2DFC8)
    static let borderInteractive = Color(hex: 0x8D8074)
    static let borderInputRest = Color(hex: 0xD9CFC4)
    static let lipNeutral = Color(hex: 0xDDD2C5)
    static let lipInk = Color(hex: 0x050404)

    static let inkPrimary = Color(hex: 0x211B18)
    static let inkSecondary = Color(hex: 0x524A44)
    static let inkTertiary = Color(hex: 0x6E655E)
    static let inkPlaceholder = Color(hex: 0x766D65)
    static let inkOnDark = Color.white

    static let brandTangerine = Color(hex: 0xFF9D4D)
    static let brandTangerineBorder = Color(hex: 0xE58335)
    static let brandTangerineLip = Color(hex: 0xD6711C)

    static let actionOrangePrimary = Color(hex: 0xC24E00)
    static let actionOrangeLip = Color(hex: 0x9A3B00)
    static let actionOrangeInk = Color(hex: 0xB34700)

    static let actionGreenPrimary = Color(hex: 0x24783C)
    static let actionGreenLip = Color(hex: 0x1B5E2F)
    static let actionGreenSoft = Color(hex: 0xE7F5EC)
    static let brandGreen = Color(hex: 0xA1CB35)

    static let dangerPrimary = Color(hex: 0xC43327)
    static let dangerLip = Color(hex: 0x9B241A)
    static let dangerInk = Color(hex: 0xB42318)
    static let dangerSoft = Color(hex: 0xFDECEC)

    static let pamGoodInk = Color(hex: 0x1E6B35)
    static let pamGoodSoft = Color(hex: 0xE7F5EC)
    static let pamCloseInk = Color(hex: 0x8C4A00)
    static let pamCloseSoft = Color(hex: 0xFFF3DB)
    static let pamRetryInk = Color(hex: 0xB42318)
    static let pamRetrySoft = Color(hex: 0xFDECEC)

    static let accentBlueSoft = Color(hex: 0xEEF4FF)
    static let accentBlueInk = Color(hex: 0x1D5FA8)
    static let accentBlueLip = Color(hex: 0x15457B)
    static let lavenderSoft = Color(hex: 0xF3EEFF)
    static let lavenderInk = Color(hex: 0x5D3FD3)

    static let sunlitCream = Color(hex: 0xFFFBF2)
    static let heroPeachBg = Color(hex: 0xFFF4E3)
    static let heroMintBg = Color(hex: 0xEAF7EE)
    static let inkWarmBrown = Color(hex: 0x5A3716)
    static let sunGold = Color(hex: 0xFFCA3A)
    static let sunGoldSoft = Color(hex: 0xFFF4CC)
    static let blobSage = Color(hex: 0xDCECC4)
    static let blobButter = Color(hex: 0xFFF0C7)
    static let blobPeach = Color(hex: 0xFFDFC2)
    static let meadowLight = Color(hex: 0xD5E69C)
    static let meadowMid = Color(hex: 0xA9CC64)
    static let meadowDeep = Color(hex: 0x7DAE44)

    static let cameraDark = Color(hex: 0x14110F)
    static let cameraGlass = Color(hex: 0x14110F, alpha: 0.60)
    static let cameraGlassStroke = Color.white.opacity(0.18)
}

extension Color {
    init(hex: UInt32, alpha: Double = 1.0) {
        let r = Double((hex >> 16) & 0xFF) / 255.0
        let g = Double((hex >> 8) & 0xFF) / 255.0
        let b = Double(hex & 0xFF) / 255.0
        self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
    }
}
