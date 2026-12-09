import Foundation

/// Pure Foundation state and sequencing core for iOS guided onboarding,
/// pre-onboarding Moments auth overlay state, 3-style camera capture planning (`AskInputStyle`),
/// and bundled sound resource mapping (ADR-0010, ADR-0011, ADR-0012).
///
/// Kept strictly free of UIKit, SwiftUI, and WordwayShared imports so macOS CI
/// can run `swiftc -typecheck` plus standalone runtime assertions in `scripts/verify-ios-guided-ux.swift`.

enum IosOnboardingStep: Int, CaseIterable, Equatable, Sendable {
    case welcome = 0
    case language = 1
    case level = 2
    case persona = 3
    case dailyGoal = 4
    case permissions = 5
    case aiSetup = 6
    case accountChoice = 7

    static func steps(enableMoments: Bool) -> [IosOnboardingStep] {
        if enableMoments {
            return allCases
        }
        return [.welcome, .language, .level, .persona, .dailyGoal, .permissions, .aiSetup]
    }

    static func totalSteps(enableMoments: Bool) -> Int {
        steps(enableMoments: enableMoments).count
    }

    var stepNumber: Int { rawValue + 1 }

    func progressFraction(enableMoments: Bool) -> Double {
        let total = Self.totalSteps(enableMoments: enableMoments)
        return min(1.0, Double(stepNumber) / Double(max(1, total)))
    }

    func next(enableMoments: Bool) -> IosOnboardingStep? {
        let ordered = Self.steps(enableMoments: enableMoments)
        guard let idx = ordered.firstIndex(of: self), idx + 1 < ordered.count else {
            return nil
        }
        return ordered[idx + 1]
    }

    var previous: IosOnboardingStep? {
        IosOnboardingStep(rawValue: rawValue - 1)
    }
}

enum IosOnboardingLanguage: String, CaseIterable, Identifiable, Equatable, Sendable {
    case en
    case ja
    case ko
    case zh
    case fr

    /// Learner-facing v1.0 target languages verified end-to-end across on-device AI, TTS, and ASR
    /// (`ADR-0014`), matching KMP `WordwayDisplayLabels.supportedV1TargetLanguages`.
    static let supportedV1Languages: [IosOnboardingLanguage] = [.en, .ja, .ko, .fr]

    var id: String { rawValue }

    var badgeText: String { rawValue.uppercased() }

    var titleVi: String {
        switch self {
        case .en: return "Tiếng Anh"
        case .ja: return "Tiếng Nhật"
        case .ko: return "Tiếng Hàn"
        case .zh: return "Tiếng Trung"
        case .fr: return "Tiếng Pháp"
        }
    }

    var subtitleVi: String {
        switch self {
        case .en: return "Giao tiếp hằng ngày, công việc và du lịch"
        case .ja: return "Từ vựng đời sống kèm phiên âm dễ đọc"
        case .ko: return "Giao tiếp tự nhiên, ẩm thực và văn hóa"
        case .zh: return "Học qua đồ vật thực tế kèm Pinyin"
        case .fr: return "Giao tiếp thanh lịch và du lịch"
        }
    }
}

enum IosOnboardingLevel: String, CaseIterable, Identifiable, Equatable, Sendable {
    case a1 = "A1"
    case a2 = "A2"
    case b1 = "B1"
    case b2 = "B2"
    case c1 = "C1"

    var id: String { rawValue }

    var signalBars: Int {
        switch self {
        case .a1: return 1
        case .a2: return 2
        case .b1: return 3
        case .b2: return 4
        case .c1: return 5
        }
    }

    var titleVi: String {
        switch self {
        case .a1: return "A1 · Mới bắt đầu"
        case .a2: return "A2 · Cơ bản"
        case .b1: return "B1 · Trung cấp"
        case .b2: return "B2 · Khá vững"
        case .c1: return "C1 · Thành thạo"
        }
    }

    var subtitleVi: String {
        switch self {
        case .a1: return "Từ vựng quen thuộc và câu ngắn dễ nhớ"
        case .a2: return "Giao tiếp tình huống đời sống hằng ngày"
        case .b1: return "Mở rộng diễn đạt tự nhiên và ví dụ thực tế"
        case .b2: return "Phân biệt sắc thái từ và cách nói bản xứ"
        case .c1: return "Ngữ cảnh chuyên sâu và cụm từ tinh tế"
        }
    }

    func nativeCode(for language: IosOnboardingLanguage) -> String {
        IosProficiencyScale.levelCode(for: language, level: self)
    }

    func titleVi(for language: IosOnboardingLanguage) -> String {
        let code = IosProficiencyScale.levelCode(for: language, level: self)
        let desc = IosProficiencyScale.levelDescriptionVi(for: language, level: self)
        return "\(code) · \(desc)"
    }
}

/// Pure Foundation projection of canonical `Level` (`A1`..`C1`) onto each target language's
/// native proficiency scale (`CEFR`, `JLPT`, `TOPIK`, `HSK`), mirroring KMP `ProficiencyScale`
/// 1:1 (`ADR-0014`) with zero WordwayShared dependency.
enum IosProficiencyScale {
    static func levelScaleName(for language: IosOnboardingLanguage) -> String {
        switch language {
        case .en, .fr: return "CEFR"
        case .ja: return "JLPT"
        case .ko: return "TOPIK"
        case .zh: return "HSK"
        }
    }

    static func levelCode(
        for language: IosOnboardingLanguage,
        level: IosOnboardingLevel
    ) -> String {
        switch language {
        case .en, .fr:
            return level.rawValue
        case .ja:
            switch level {
            case .a1: return "N5"
            case .a2: return "N4"
            case .b1: return "N3"
            case .b2: return "N2"
            case .c1: return "N1"
            }
        case .ko:
            switch level {
            case .a1: return "TOPIK 1"
            case .a2: return "TOPIK 2"
            case .b1: return "TOPIK 3"
            case .b2: return "TOPIK 4"
            case .c1: return "TOPIK 5–6"
            }
        case .zh:
            switch level {
            case .a1: return "HSK 1"
            case .a2: return "HSK 2"
            case .b1: return "HSK 3"
            case .b2: return "HSK 4"
            case .c1: return "HSK 5"
            }
        }
    }

    static func levelDescriptionVi(
        for language: IosOnboardingLanguage,
        level: IosOnboardingLevel
    ) -> String {
        _ = language
        switch level {
        case .a1: return "Mới bắt đầu"
        case .a2: return "Sơ cấp"
        case .b1: return "Trung cấp"
        case .b2: return "Trung cao cấp"
        case .c1: return "Thành thạo"
        }
    }

    static func trackBadge(
        for language: IosOnboardingLanguage,
        level: IosOnboardingLevel
    ) -> String {
        "\(language.badgeText) · \(levelCode(for: language, level: level))"
    }
}

enum IosOnboardingPersona: String, CaseIterable, Identifiable, Equatable, Sendable {
    case buddy = "BUDDY"
    case coach = "COACH"
    case traveler = "TRAVELER"

    var id: String { rawValue }
}

struct IosOnboardingDraft: Equatable, Sendable {
    static let validDailyGoalMinutes: [Int] = [5, 10, 15, 20]

    var step: IosOnboardingStep
    var targetLanguage: IosOnboardingLanguage
    var level: IosOnboardingLevel
    var persona: IosOnboardingPersona
    var dailyGoalMinutes: Int
    var enableMoments: Bool

    init(
        step: IosOnboardingStep = .welcome,
        targetLanguage: IosOnboardingLanguage = .en,
        level: IosOnboardingLevel = .a1,
        persona: IosOnboardingPersona = .buddy,
        dailyGoalMinutes: Int = 10,
        enableMoments: Bool = false
    ) {
        self.step = step
        self.targetLanguage = targetLanguage
        self.level = level
        self.persona = persona
        self.dailyGoalMinutes = dailyGoalMinutes
        self.enableMoments = enableMoments
    }

    var stepIndex: Int { step.rawValue }

    var totalSteps: Int {
        IosOnboardingStep.totalSteps(enableMoments: enableMoments)
    }

    var progressFraction: Double {
        step.progressFraction(enableMoments: enableMoments)
    }

    var isValidDailyGoal: Bool {
        Self.validDailyGoalMinutes.contains(dailyGoalMinutes)
    }

    var isFinalStep: Bool {
        step.next(enableMoments: enableMoments) == nil
    }

    var canGoBack: Bool {
        step.previous != nil
    }

    var canAdvance: Bool {
        switch step {
        case .welcome, .language, .level, .persona, .permissions:
            return true
        case .dailyGoal, .aiSetup, .accountChoice:
            return isValidDailyGoal
        }
    }

    func advance() -> IosOnboardingDraft {
        guard canAdvance, let nextStep = step.next(enableMoments: enableMoments) else { return self }
        var copy = self
        copy.step = nextStep
        return copy
    }

    func back() -> IosOnboardingDraft {
        guard let previousStep = step.previous else { return self }
        var copy = self
        copy.step = previousStep
        return copy
    }

    func selectingLanguage(_ language: IosOnboardingLanguage) -> IosOnboardingDraft {
        var copy = self
        copy.targetLanguage = language
        return copy
    }

    func selectingLevel(_ level: IosOnboardingLevel) -> IosOnboardingDraft {
        var copy = self
        copy.level = level
        return copy
    }

    func selectingPersona(_ persona: IosOnboardingPersona) -> IosOnboardingDraft {
        var copy = self
        copy.persona = persona
        return copy
    }

    func selectingDailyGoal(_ minutes: Int) -> IosOnboardingDraft {
        guard Self.validDailyGoalMinutes.contains(minutes) else { return self }
        var copy = self
        copy.dailyGoalMinutes = minutes
        return copy
    }
}

struct IosGallerySelectionPlan: Equatable, Sendable {
    let shouldAutoInferImmediately: Bool
    let shouldShowReturnToLiveCamera: Bool
    let shouldShowRecropAction: Bool
    let shouldSwitchToStaticBackdrop: Bool
}

struct IosVoiceStartPlan: Equatable, Sendable {
    let shouldCaptureLiveFrameBeforeAsr: Bool
    let shouldReuseAnchoredPhoto: Bool
    let shouldDuckBackgroundMusic: Bool
}

struct IosTextSubmissionPlan: Equatable, Sendable {
    let canSubmit: Bool
    let normalizedQuestion: String
    let shouldCaptureLiveFrameBeforeSubmit: Bool
    let shouldAttachPhoto: Bool
}

enum IosCameraCapturePlanner {
    static func planGallerySelection() -> IosGallerySelectionPlan {
        IosGallerySelectionPlan(
            shouldAutoInferImmediately: true,
            shouldShowReturnToLiveCamera: true,
            shouldShowRecropAction: true,
            shouldSwitchToStaticBackdrop: true
        )
    }

    static func planVoiceStart(
        hasAnchoredGalleryPhoto: Bool,
        isLiveCameraActive: Bool
    ) -> IosVoiceStartPlan {
        let captureBeforeAsr = !hasAnchoredGalleryPhoto && isLiveCameraActive
        return IosVoiceStartPlan(
            shouldCaptureLiveFrameBeforeAsr: captureBeforeAsr,
            shouldReuseAnchoredPhoto: hasAnchoredGalleryPhoto,
            shouldDuckBackgroundMusic: true
        )
    }

    static func planTextSubmission(
        question: String,
        includePhoto: Bool,
        hasAnchoredPhoto: Bool,
        isLiveCameraActive: Bool
    ) -> IosTextSubmissionPlan {
        let trimmed = question.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return IosTextSubmissionPlan(
                canSubmit: false,
                normalizedQuestion: "",
                shouldCaptureLiveFrameBeforeSubmit: false,
                shouldAttachPhoto: false
            )
        }
        let captureBeforeSubmit = includePhoto && !hasAnchoredPhoto && isLiveCameraActive
        return IosTextSubmissionPlan(
            canSubmit: true,
            normalizedQuestion: trimmed,
            shouldCaptureLiveFrameBeforeSubmit: captureBeforeSubmit,
            shouldAttachPhoto: includePhoto
        )
    }

    static func shouldHideBottomNavBar(
        isResultVisible: Bool,
        isKeyboardVisible: Bool = false,
        isSheetOpen: Bool
    ) -> Bool {
        isResultVisible || isKeyboardVisible || isSheetOpen
    }

    static func shouldShowOfflineModelSetupCard(
        isOfflineCoreReady: Bool,
        isOfflineProcessing: Bool,
        isCameraPermissionBlocked: Bool,
        isTextInputStyle: Bool = false
    ) -> Bool {
        !isOfflineCoreReady && isOfflineProcessing && !isCameraPermissionBlocked && !isTextInputStyle
    }
}

/// Preserves the learner's active onboarding step and draft selections while presenting
/// the full-screen pre-onboarding Moments auth overlay with non-destructive Back (ADR-0012).
struct IosPreOnboardingAuthFlow: Equatable, Sendable {
    var draft: IosOnboardingDraft
    var isAuthOverlayPresented: Bool

    init(
        draft: IosOnboardingDraft = IosOnboardingDraft(),
        isAuthOverlayPresented: Bool = false
    ) {
        self.draft = draft
        self.isAuthOverlayPresented = isAuthOverlayPresented
    }

    func openAuthOverlay() -> IosPreOnboardingAuthFlow {
        IosPreOnboardingAuthFlow(draft: draft, isAuthOverlayPresented: true)
    }

    func dismissAuthOverlay() -> IosPreOnboardingAuthFlow {
        IosPreOnboardingAuthFlow(draft: draft, isAuthOverlayPresented: false)
    }
}

enum IosSoundCueResource: String, CaseIterable, Equatable, Sendable {
    case tap = "ww_tap"
    case correctStep1 = "ww_correct_1"
    case correctStep2 = "ww_correct_2"
    case correctStep3 = "ww_correct_3"
    case wrongSoft = "ww_wrong_soft"
    case cardSaved = "ww_card_saved"
    case lessonFanfare = "ww_lesson_fanfare"
    case onboardingWelcome = "ww_onboarding_welcome"
}

enum IosSoundResourceCatalog {
    static let bgmResourceName: String = "ww_upbeat_bgm_loop"
    static let audioFileExtension: String = "wav"
    static let resourceSubdirectory: String = "Sounds"
    static let activeBgmVolume: Float = 0.45
    static let duckedBgmVolume: Float = 0.10
    static let bgmDuckFadeDurationSeconds: TimeInterval = 0.12

    static let expectedFilenames: [String] = [
        "ww_tap.wav",
        "ww_correct_1.wav",
        "ww_correct_2.wav",
        "ww_correct_3.wav",
        "ww_wrong_soft.wav",
        "ww_card_saved.wav",
        "ww_onboarding_welcome.wav",
        "ww_lesson_fanfare.wav",
        "ww_upbeat_bgm_loop.wav",
    ]
}

/// Pure Foundation 3D golden-angle Fibonacci lattice unit point for the dotted-sphere thinking orb
/// (`ADR-0013`).
struct IosSphereUnitPoint: Equatable, Sendable {
    let x: Double
    let y: Double
    let z: Double
    let colorPhase: Double
    let index: Int
}

/// Perspective-projected 2D particle dot sorted back-to-front by normalized `depth` (`0` far, `1` near).
struct IosProjectedSphereDot: Equatable, Sendable {
    let x: Double
    let y: Double
    let radius: Double
    let alpha: Double
    let colorPhase: Double
    let depth: Double
}

/// Pure Foundation 3D Fibonacci dotted-sphere particle generator and perspective projector for
/// `WordwayThinkingSphereOverlay` (`ADR-0013`), matching Android's 3D dotted-sphere math.
enum IosFibonacciSphereProjector {
    static let defaultPointCount: Int = 144
    static let goldenAngleRadians: Double = Double.pi * (3.0 - sqrt(5.0))
    static let cameraDistance: Double = 3.2

    static func unitPoints(count: Int = defaultPointCount) -> [IosSphereUnitPoint] {
        guard count > 0 else { return [] }
        let total = Double(count)
        var points: [IosSphereUnitPoint] = []
        points.reserveCapacity(count)
        for idx in 0..<count {
            let fraction = (Double(idx) + 0.5) / total
            let y = 1.0 - 2.0 * fraction
            let ringRadius = sqrt(max(0.0, 1.0 - y * y))
            let theta = goldenAngleRadians * Double(idx)
            let x = cos(theta) * ringRadius
            let z = sin(theta) * ringRadius
            let azimuth = (atan2(z, x) / (2.0 * Double.pi) + 1.0).truncatingRemainder(dividingBy: 1.0)
            let colorPhase = (0.55 * fraction + 0.45 * azimuth).truncatingRemainder(dividingBy: 1.0)
            points.append(
                IosSphereUnitPoint(
                    x: x,
                    y: y,
                    z: z,
                    colorPhase: colorPhase,
                    index: idx
                )
            )
        }
        return points
    }

    static func project(
        unitPoints: [IosSphereUnitPoint],
        centerX: Double,
        centerY: Double,
        sphereRadius: Double,
        elapsedSeconds: Double,
        animateMotion: Bool = true
    ) -> [IosProjectedSphereDot] {
        guard !unitPoints.isEmpty, sphereRadius > 0.0 else { return [] }
        let yaw = animateMotion ? (elapsedSeconds * 0.72) : 0.42
        let pitch = animateMotion ? (0.28 + 0.16 * sin(elapsedSeconds * 0.55)) : 0.26
        let wavePhase = animateMotion ? (elapsedSeconds * 2.15) : 0.0
        let colorDrift = animateMotion ? (elapsedSeconds * 0.08) : 0.0

        let cosY = cos(yaw)
        let sinY = sin(yaw)
        let cosP = cos(pitch)
        let sinP = sin(pitch)
        let radiusScale = sphereRadius / 104.0

        var projected: [IosProjectedSphereDot] = []
        projected.reserveCapacity(unitPoints.count)

        for pt in unitPoints {
            let breath = animateMotion
                ? (1.0 + 0.065 * sin(wavePhase + pt.y * 2.8 + pt.colorPhase * Double.pi * 2.0))
                : 1.0
            let x1 = pt.x * cosY + pt.z * sinY
            let z1 = -pt.x * sinY + pt.z * cosY
            let y2 = pt.y * cosP - z1 * sinP
            let z2 = pt.y * sinP + z1 * cosP

            let denom = max(0.6, cameraDistance - z2 * breath)
            let perspective = cameraDistance / denom
            let screenX = centerX + x1 * breath * sphereRadius * perspective
            let screenY = centerY + y2 * breath * sphereRadius * perspective
            let depth = max(0.0, min(1.0, (z2 + 1.0) * 0.5))
            let dotRadius = (0.95 + 2.15 * pow(depth, 1.35)) * radiusScale
            let alpha = 0.16 + 0.82 * pow(depth, 1.50)
            let shiftedPhase = (pt.colorPhase + colorDrift).truncatingRemainder(dividingBy: 1.0)
            let normalizedPhase = shiftedPhase < 0.0 ? (shiftedPhase + 1.0) : shiftedPhase

            projected.append(
                IosProjectedSphereDot(
                    x: screenX,
                    y: screenY,
                    radius: dotRadius,
                    alpha: alpha,
                    colorPhase: normalizedPhase,
                    depth: depth
                )
            )
        }

        projected.sort { $0.depth < $1.depth }
        return projected
    }
}
