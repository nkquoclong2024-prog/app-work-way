import Foundation

/// Pure Foundation state and sequencing core for iOS guided onboarding,
/// 3-style camera capture planning (`AskInputStyle`), Moments date-of-birth formatting,
/// and bundled sound resource mapping (ADR-0010, ADR-0011).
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

/// Pure Foundation formatter & age-gate helper for the 3-field `Ngày / Tháng / Năm`
/// Moments sign-up date-of-birth row (ADR-0011).
enum IosMomentsDateOfBirthFormatter {
    static func formatIso(day: String, month: String, year: String) -> String? {
        let dTrim = day.trimmingCharacters(in: .whitespacesAndNewlines)
        let mTrim = month.trimmingCharacters(in: .whitespacesAndNewlines)
        let yTrim = year.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !dTrim.isEmpty,
              !mTrim.isEmpty,
              yTrim.count == 4,
              dTrim.allSatisfy(\.isASCII),
              mTrim.allSatisfy(\.isASCII),
              yTrim.allSatisfy(\.isASCII),
              dTrim.allSatisfy(\.isNumber),
              mTrim.allSatisfy(\.isNumber),
              yTrim.allSatisfy(\.isNumber),
              let d = Int(dTrim),
              let m = Int(mTrim),
              let y = Int(yTrim),
              (1900...2100).contains(y),
              (1...12).contains(m),
              (1...31).contains(d) else {
            return nil
        }

        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0) ?? .current
        var components = DateComponents()
        components.year = y
        components.month = m
        components.day = d
        guard let date = calendar.date(from: components) else {
            return nil
        }
        let verified = calendar.dateComponents([.year, .month, .day], from: date)
        guard verified.year == y, verified.month == m, verified.day == d else {
            return nil
        }
        return String(format: "%04d-%02d-%02d", y, m, d)
    }

    static func isAtLeastAge(
        day: String,
        month: String,
        year: String,
        minimumAgeYears: Int = 16,
        referenceDate: Date = Date(),
        timeZone: TimeZone = TimeZone(identifier: "Asia/Ho_Chi_Minh") ?? .current
    ) -> Bool? {
        guard let iso = formatIso(day: day, month: month, year: year) else {
            return nil
        }
        let parts = iso.split(separator: "-")
        guard parts.count == 3,
              let birthYear = Int(parts[0]),
              let birthMonth = Int(parts[1]),
              let birthDay = Int(parts[2]) else {
            return nil
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let now = calendar.dateComponents([.year, .month, .day], from: referenceDate)
        guard let nowYear = now.year, let nowMonth = now.month, let nowDay = now.day else {
            return nil
        }
        var age = nowYear - birthYear
        if nowMonth < birthMonth || (nowMonth == birthMonth && nowDay < birthDay) {
            age -= 1
        }
        return age >= minimumAgeYears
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
    static let activeBgmVolume: Float = 0.25
    static let duckedBgmVolume: Float = 0.05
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
