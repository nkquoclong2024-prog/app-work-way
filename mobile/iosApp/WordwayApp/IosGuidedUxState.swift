import Foundation

/// Pure Foundation state and sequencing core for iOS guided onboarding,
/// 3-style camera capture planning (`AskInputStyle`), and bundled sound resource mapping (ADR-0010).
///
/// Kept strictly free of UIKit, SwiftUI, and WordwayShared imports so macOS CI
/// can run `swiftc -typecheck` plus standalone runtime assertions in `scripts/verify-ios-guided-ux.swift`.

enum IosOnboardingStep: Int, CaseIterable, Equatable, Sendable {
    case welcome = 0
    case language = 1
    case levelAndPersona = 2
    case dailyGoal = 3
    case permissions = 4
    case aiSetup = 5

    static let totalSteps: Int = 6

    var stepNumber: Int { rawValue + 1 }

    var progressFraction: Double {
        Double(stepNumber) / Double(Self.totalSteps)
    }

    var next: IosOnboardingStep? {
        IosOnboardingStep(rawValue: rawValue + 1)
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

    init(
        step: IosOnboardingStep = .welcome,
        targetLanguage: IosOnboardingLanguage = .en,
        level: IosOnboardingLevel = .a1,
        persona: IosOnboardingPersona = .buddy,
        dailyGoalMinutes: Int = 10
    ) {
        self.step = step
        self.targetLanguage = targetLanguage
        self.level = level
        self.persona = persona
        self.dailyGoalMinutes = dailyGoalMinutes
    }

    var stepIndex: Int { step.rawValue }

    var progressFraction: Double { step.progressFraction }

    var isValidDailyGoal: Bool {
        Self.validDailyGoalMinutes.contains(dailyGoalMinutes)
    }

    var isFinalStep: Bool {
        step == .aiSetup
    }

    var canGoBack: Bool {
        step.previous != nil
    }

    var canAdvance: Bool {
        switch step {
        case .welcome, .language, .levelAndPersona, .permissions:
            return true
        case .dailyGoal, .aiSetup:
            return isValidDailyGoal
        }
    }

    func advance() -> IosOnboardingDraft {
        guard canAdvance, let nextStep = step.next else { return self }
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
        isTextComposerActive: Bool,
        isSheetOpen: Bool
    ) -> Bool {
        isResultVisible || isTextComposerActive || isSheetOpen
    }

    static func shouldShowOfflineModelSetupCard(
        isOfflineCoreReady: Bool,
        isOfflineProcessing: Bool,
        isCameraPermissionBlocked: Bool
    ) -> Bool {
        !isOfflineCoreReady && isOfflineProcessing && !isCameraPermissionBlocked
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
    static let activeBgmVolume: Float = 0.24
    static let silencedBgmVolume: Float = 0.0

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
