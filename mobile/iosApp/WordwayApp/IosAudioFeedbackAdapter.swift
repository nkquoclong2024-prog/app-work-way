import AVFoundation
import Foundation
#if canImport(Speech)
import Speech
#endif
import WordwayShared

/// Thin native iOS `AVAudioPlayer` sound-effects & looping background-music player satisfying
/// KMP `SoundEffectsPort` (ADR-0010). Ducking policy and preferences are owned exclusively by
/// KMP `AudioFeedbackCoordinator`; this adapter simply plays/pauses audio and restores `.ambient`
/// playback safely after microphone capture ends.
final class IosSoundEffectsBridgeAdapter: NSObject, IosSoundEffectsBridge {
    private let lock = NSLock()
    private var effectPlayers: [IosSoundCueResource: AVAudioPlayer] = [:]
    private var bgmPlayer: AVAudioPlayer?
    private var bgmPlayingRequested: Bool = false
    private var isDucked: Bool = false

    func playEffect(cue: SoundCue) {
        let resource = Self.mapResource(for: cue)
        lock.lock()
        defer { lock.unlock() }
        configureAmbientPlaybackSessionIfSafe()
        guard let player = effectPlayerLocked(for: resource) else { return }
        player.currentTime = 0
        player.volume = (resource == .lessonFanfare || resource == .onboardingWelcome) ? 0.90 : 0.82
        player.play()
    }

    func setBackgroundMusicPlaying(playing: Bool) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        bgmPlayingRequested = playing
        return applyBgmStateLocked()
    }

    func duckBackgroundMusic(ducked: Bool) {
        lock.lock()
        defer { lock.unlock() }
        isDucked = ducked
        _ = applyBgmStateLocked()
    }

    func stopAll() {
        lock.lock()
        defer { lock.unlock() }
        bgmPlayingRequested = false
        isDucked = false
        for player in effectPlayers.values {
            player.stop()
            player.currentTime = 0
        }
        bgmPlayer?.stop()
        bgmPlayer?.currentTime = 0
    }

    @discardableResult
    private func applyBgmStateLocked() -> Bool {
        if bgmPlayingRequested {
            configureAmbientPlaybackSessionIfSafe()
            guard let player = bgmPlayerLocked() else { return false }
            let targetVolume = isDucked
                ? IosSoundResourceCatalog.duckedBgmVolume
                : IosSoundResourceCatalog.activeBgmVolume
            if player.isPlaying {
                player.setVolume(
                    targetVolume,
                    fadeDuration: IosSoundResourceCatalog.bgmDuckFadeDurationSeconds
                )
                return true
            }
            player.volume = targetVolume
            if player.play() && player.isPlaying {
                return true
            }
            // Recreate AVAudioPlayer once if audio-session interruption invalidated the cached instance.
            bgmPlayer = nil
            guard let freshPlayer = bgmPlayerLocked() else { return false }
            freshPlayer.volume = targetVolume
            return freshPlayer.play() && freshPlayer.isPlaying
        } else {
            if let player = bgmPlayer, player.isPlaying {
                player.pause()
                return !player.isPlaying
            }
            return true
        }
    }

    private func effectPlayerLocked(for resource: IosSoundCueResource) -> AVAudioPlayer? {
        if let cached = effectPlayers[resource] {
            return cached
        }
        guard let url = Self.resolveBundledAudioUrl(resourceName: resource.rawValue),
              let player = try? AVAudioPlayer(contentsOf: url) else {
            return nil
        }
        player.prepareToPlay()
        effectPlayers[resource] = player
        return player
    }

    private func bgmPlayerLocked() -> AVAudioPlayer? {
        if let existing = bgmPlayer {
            return existing
        }
        guard let url = Self.resolveBundledAudioUrl(resourceName: IosSoundResourceCatalog.bgmResourceName),
              let player = try? AVAudioPlayer(contentsOf: url) else {
            return nil
        }
        player.numberOfLoops = -1
        player.volume = IosSoundResourceCatalog.activeBgmVolume
        player.prepareToPlay()
        bgmPlayer = player
        return player
    }

    private func configureAmbientPlaybackSessionIfSafe() {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        if !isDucked {
            if session.category != .ambient {
                try? session.setCategory(.ambient, options: [.mixWithOthers])
            }
            try? session.setActive(true)
        } else if session.category != .playAndRecord {
            try? session.setCategory(.ambient, options: [.mixWithOthers])
            try? session.setActive(true)
        }
        #endif
    }

    static func resolveBundledAudioUrl(resourceName: String, bundle: Bundle = .main) -> URL? {
        bundle.url(
            forResource: resourceName,
            withExtension: IosSoundResourceCatalog.audioFileExtension,
            subdirectory: IosSoundResourceCatalog.resourceSubdirectory
        ) ?? bundle.url(
            forResource: resourceName,
            withExtension: IosSoundResourceCatalog.audioFileExtension
        )
    }

    private static func mapResource(for cue: SoundCue) -> IosSoundCueResource {
        switch cue {
        case .tap: return .tap
        case .correctStep1: return .correctStep1
        case .correctStep2: return .correctStep2
        case .correctStep3: return .correctStep3
        case .wrongSoft: return .wrongSoft
        case .cardSaved: return .cardSaved
        case .lessonFanfare: return .lessonFanfare
        case .onboardingWelcome: return .onboardingWelcome
        default: return .tap
        }
    }
}

/// Callback-based iOS `SFSpeechRecognizer` bridge satisfying KMP `IosSpeechRecognizerBridge`
/// (ADR-0010). Shares the live `IosSpeechRecognizerAdapter` owned by `WordwayStore` so SwiftUI
/// retains reactive waveform and partial-transcript bindings while KMP coordinates BGM ducking.
final class IosSpeechRecognizerBridgeAdapter: NSObject, IosSpeechRecognizerBridge {
    private let adapter: IosSpeechRecognizerAdapter
    private let isOnlineProvider: () -> Bool
    private let requireOnDeviceOnlyProvider: () -> Bool
    private let lock = NSLock()
    private var activeCompletion: ((SpeechRecognitionResult) -> Void)?

    init(
        adapter: IosSpeechRecognizerAdapter,
        isOnlineProvider: @escaping () -> Bool = { false },
        requireOnDeviceOnlyProvider: @escaping () -> Bool = { true }
    ) {
        self.adapter = adapter
        self.isOnlineProvider = isOnlineProvider
        self.requireOnDeviceOnlyProvider = requireOnDeviceOnlyProvider
        super.init()
    }

    func isAvailable(language: LanguageCode) -> Bool {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        let tag = Self.bcp47Tag(for: language)
        guard let recognizer = SFSpeechRecognizer(locale: Locale(identifier: tag)),
              recognizer.isAvailable else {
            return false
        }
        if requireOnDeviceOnlyProvider() {
            return recognizer.supportsOnDeviceRecognition
        }
        return recognizer.supportsOnDeviceRecognition || isOnlineProvider()
        #else
        return false
        #endif
    }

    func listenOnce(
        languageTag: String,
        onPartial: @escaping (String) -> Void,
        onRmsChanged: @escaping (KotlinFloat) -> Void,
        onComplete: @escaping (SpeechRecognitionResult) -> Void
    ) {
        let previousCompletion: ((SpeechRecognitionResult) -> Void)?
        lock.lock()
        previousCompletion = activeCompletion
        activeCompletion = onComplete
        lock.unlock()
        previousCompletion?(SpeechRecognitionResultCancelled.shared)

        let recognizer = adapter
        Task { @MainActor [weak self] in
            guard let self else { return }
            let started = recognizer.startListening(
                localeIdentifier: languageTag,
                onPartial: { partial in
                    onPartial(partial)
                },
                onRmsChanged: { rms in
                    onRmsChanged(KotlinFloat(value: rms))
                },
                onResult: { [weak self] dictationResult in
                    guard let self else { return }
                    let cleaned = dictationResult.transcript?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    let mapped: SpeechRecognitionResult
                    if !cleaned.isEmpty {
                        mapped = SpeechRecognitionResultTranscript(text: cleaned)
                    } else {
                        mapped = SpeechRecognitionResultFailed(
                            reason: "Không nghe rõ giọng nói.",
                            shouldFallbackToAudio: dictationResult.shouldFallbackToAudioCapture
                        )
                    }
                    self.completeOnce(mapped)
                }
            )
            if !started {
                self.completeOnce(
                    SpeechRecognitionResultUnavailable(
                        reason: "Nhận dạng giọng nói trên thiết bị chưa sẵn sàng."
                    )
                )
            }
        }
    }

    func stopListening() {
        let recognizer = adapter
        Task { @MainActor in
            recognizer.stopListening()
        }
    }

    func cancel() {
        completeOnce(SpeechRecognitionResultCancelled.shared)
        let recognizer = adapter
        Task { @MainActor in
            recognizer.cancel()
        }
    }

    private func completeOnce(_ result: SpeechRecognitionResult) {
        let callback: ((SpeechRecognitionResult) -> Void)?
        lock.lock()
        callback = activeCompletion
        activeCompletion = nil
        lock.unlock()
        callback?(result)
    }

    private static func bcp47Tag(for language: LanguageCode) -> String {
        switch language {
        case .vi: return "vi-VN"
        case .en: return "en-US"
        case .ja: return "ja-JP"
        case .ko: return "ko-KR"
        case .zh: return "zh-CN"
        case .fr: return "fr-FR"
        default: return "vi-VN"
        }
    }
}
