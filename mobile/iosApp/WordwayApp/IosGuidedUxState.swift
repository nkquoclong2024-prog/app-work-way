import Foundation

/// Pure Foundation state and sequencing core for iOS guided onboarding,
/// 3-style camera capture planning (`AskInputStyle`), audio/BGM ducking,
/// and bundled sound resource mapping (ADR-0010).
///
/// Kept strictly free of UIKit, SwiftUI, and WordwayShared imports so macOS CI
/// can run `swiftc -typecheck` (Swift 5.9 and Swift 6) plus standalone runtime assertions.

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

struct IosOnboardingDraft: Equatable, Sendable {
    static let validDailyGoalMinutes: [Int] = [5, 10, 15, 20]
    static let supportedTargetLanguages: [String] = ["en", "ja", "ko", "zh", "fr"]
    static let supportedLevels: [String] = ["A1", "A2", "B1", "B2", "C1"]
    static let supportedPersonas: [String] = ["BUDDY", "COACH", "TRAVELER"]

    var step: IosOnboardingStep
    var targetLanguageCode: String
    var levelCode: String
    var personaCode: String
    var dailyGoalMinutes: Int

    init(
        step: IosOnboardingStep = .welcome,
        targetLanguageCode: String = "en",
        levelCode: String = "A1",
        personaCode: String = "BUDDY",
        dailyGoalMinutes: Int = 10
    ) {
        self.step = step
        self.targetLanguageCode = targetLanguageCode
        self.levelCode = levelCode
        self.personaCode = personaCode
        self.dailyGoalMinutes = dailyGoalMinutes
    }

    var stepIndex: Int { step.rawValue }

    var progressFraction: Double { step.progressFraction }

    var isValidLanguage: Bool {
        Self.supportedTargetLanguages.contains(targetLanguageCode.lowercased())
    }

    var isValidLevel: Bool {
        Self.supportedLevels.contains(levelCode.uppercased())
    }

    var isValidPersona: Bool {
        Self.supportedPersonas.contains(personaCode.uppercased())
    }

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
        case .welcome:
            return true
        case .language:
            return isValidLanguage
        case .levelAndPersona:
            return isValidLevel && isValidPersona
        case .dailyGoal:
            return isValidDailyGoal
        case .permissions:
            return true
        case .aiSetup:
            return isValidLanguage && isValidLevel && isValidPersona && isValidDailyGoal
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

    func selectingLanguage(_ code: String) -> IosOnboardingDraft {
        let normalized = code.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard Self.supportedTargetLanguages.contains(normalized) else { return self }
        var copy = self
        copy.targetLanguageCode = normalized
        return copy
    }

    func selectingLevel(_ code: String) -> IosOnboardingDraft {
        let normalized = code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.supportedLevels.contains(normalized) else { return self }
        var copy = self
        copy.levelCode = normalized
        return copy
    }

    func selectingPersona(_ code: String) -> IosOnboardingDraft {
        let normalized = code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        guard Self.supportedPersonas.contains(normalized) else { return self }
        var copy = self
        copy.personaCode = normalized
        return copy
    }

    func selectingDailyGoal(_ minutes: Int) -> IosOnboardingDraft {
        guard Self.validDailyGoalMinutes.contains(minutes) else { return self }
        var copy = self
        copy.dailyGoalMinutes = minutes
        return copy
    }
}

/// Canonical 3-style camera input selection mirroring KMP `AskInputStyle` (`Kiểu hỏi`).
enum IosCameraInputStyle: String, CaseIterable, Equatable, Sendable {
    case photo = "PHOTO"
    case voice = "VOICE"
    case text = "TEXT"

    var labelVi: String {
        switch self {
        case .photo: return "Chụp"
        case .voice: return "Nói"
        case .text: return "Nhập"
        }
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

struct IosAudioDuckingState: Equatable, Sendable {
    static let activeBgmVolume: Float = 0.24
    static let silencedBgmVolume: Float = 0.0

    var bgmWanted: Bool
    var bgmEnabled: Bool
    var ttsSpeaking: Bool
    var micActive: Bool

    init(
        bgmWanted: Bool = false,
        bgmEnabled: Bool = true,
        ttsSpeaking: Bool = false,
        micActive: Bool = false
    ) {
        self.bgmWanted = bgmWanted
        self.bgmEnabled = bgmEnabled
        self.ttsSpeaking = ttsSpeaking
        self.micActive = micActive
    }

    var isDuckedOrPaused: Bool {
        ttsSpeaking || micActive
    }

    var shouldPlayBgm: Bool {
        bgmWanted && bgmEnabled && !isDuckedOrPaused
    }

    var effectiveBgmVolume: Float {
        shouldPlayBgm ? Self.activeBgmVolume : Self.silencedBgmVolume
    }

    func withBgmWanted(_ wanted: Bool) -> IosAudioDuckingState {
        var copy = self
        copy.bgmWanted = wanted
        return copy
    }

    func withBgmEnabled(_ enabled: Bool) -> IosAudioDuckingState {
        var copy = self
        copy.bgmEnabled = enabled
        return copy
    }

    func withTtsSpeaking(_ speaking: Bool) -> IosAudioDuckingState {
        var copy = self
        copy.ttsSpeaking = speaking
        return copy
    }

    func withMicActive(_ active: Bool) -> IosAudioDuckingState {
        var copy = self
        copy.micActive = active
        return copy
    }

    func reset() -> IosAudioDuckingState {
        IosAudioDuckingState(
            bgmWanted: false,
            bgmEnabled: bgmEnabled,
            ttsSpeaking: false,
            micActive: false
        )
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

    static func resourceName(for cue: IosSoundCueResource) -> String {
        cue.rawValue
    }

    static func resourceName(forCorrectStreak consecutiveCorrect: Int) -> String {
        if consecutiveCorrect <= 1 {
            return IosSoundCueResource.correctStep1.rawValue
        } else if consecutiveCorrect == 2 {
            return IosSoundCueResource.correctStep2.rawValue
        } else {
            return IosSoundCueResource.correctStep3.rawValue
        }
    }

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

enum IosSessionTimeFormatter {
    static func formatElapsedSeconds(_ seconds: Int) -> String {
        let clamped = max(0, seconds)
        let mins = clamped / 60
        let secs = clamped % 60
        if mins == 0 {
            return "\(secs)s"
        }
        return String(format: "%d:%02d", mins, secs)
    }
}
