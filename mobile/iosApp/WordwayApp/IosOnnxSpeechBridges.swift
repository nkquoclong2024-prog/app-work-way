import AVFoundation
import Foundation
#if canImport(UIKit)
import UIKit
#endif
#if canImport(onnxruntime_objc)
import onnxruntime_objc
#endif
import WordwayShared

/// Optional injectable neural TTS synthesis hook returning playable WAV/PCM audio bytes
/// for an installed, manifest-verified ONNX speech pack (ADR-0010).
typealias IosOnnxTtsSynthesisHandler = (
    _ loadedPack: IosLoadedOnnxSpeechPack,
    _ text: String,
    _ languageIso: String,
    _ speechRate: Float,
    _ voiceId: String?
) async throws -> Data

/// Optional injectable neural ASR transcription hook for an installed, manifest-verified
/// ONNX speech pack (ADR-0010).
typealias IosOnnxAsrTranscriptionHandler = (
    _ loadedPack: IosLoadedOnnxSpeechPack,
    _ languageIso: String,
    _ languageTag: String,
    _ onPartial: @escaping (String) -> Void,
    _ onRmsChanged: @escaping (Float) -> Void
) async throws -> String?

/// Native iOS ONNX neural TTS bridge behind KMP `CompositeNeuralTextToSpeechPort` (ADR-0010).
///
/// Validates extracted pack manifests via `IosOnnxSpeechSessionRegistry`, links optionally against
/// a local `onnxruntime_objc` XCFramework with zero third-party SPM dependencies, evicts sessions
/// on KMP `SpeechMemoryGate` signals and iOS memory warnings, and signals clean unavailable errors
/// when no native ONNX runtime is linked so KMP falls back instantaneously to `AVSpeechSynthesizer`.
final class IosNeuralTtsBridgeAdapter: NSObject, IosNeuralTtsBridge, AVAudioPlayerDelegate {
    let sessionRegistry: IosOnnxSpeechSessionRegistry
    private let synthesisHandler: IosOnnxTtsSynthesisHandler?
    private let lock = NSLock()
    private var activeTask: Task<Void, Never>?
    private var activePlayer: AVAudioPlayer?
    private var activeCompletion: ((String?) -> Void)?
    private var memoryWarningObserver: NSObjectProtocol?
    #if canImport(onnxruntime_objc)
    private var ortEnvironment: ORTEnv?
    private var ortSessionsByPackId: [String: [ORTSession]] = [:]
    #endif

    static var isNativeOnnxRuntimeLinked: Bool {
        #if canImport(onnxruntime_objc)
        return true
        #else
        return false
        #endif
    }

    init(
        sessionRegistry: IosOnnxSpeechSessionRegistry = IosOnnxSpeechSessionRegistry(),
        synthesisHandler: IosOnnxTtsSynthesisHandler? = nil
    ) {
        self.sessionRegistry = sessionRegistry
        self.synthesisHandler = synthesisHandler
        super.init()
        #if canImport(UIKit) && os(iOS)
        memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.evictSessions()
        }
        #endif
    }

    deinit {
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        evictSessions()
    }

    func speak(
        pack: ResolvedSpeechPack,
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        completion: @escaping (String?) -> Void
    ) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            completion(nil)
            return
        }
        guard IosOnnxSpeechPackRouter.role(forPackId: pack.packId) == .tts,
              IosOnnxSpeechPackRouter.supportsLanguage(packId: pack.packId, isoCode: language.isoCode) else {
            completion("Gói giọng nói ONNX không hỗ trợ ngôn ngữ \(language.isoCode).")
            return
        }

        let loadedPack: IosLoadedOnnxSpeechPack
        do {
            loadedPack = try sessionRegistry.loadPack(
                packId: pack.packId,
                directoryPath: pack.directoryPath
            )
        } catch {
            completion(error.localizedDescription)
            return
        }

        if let handler = synthesisHandler {
            stop()
            lock.lock()
            activeCompletion = completion
            let task = Task.detached(priority: .userInitiated) { [weak self] in
                guard let self else { return }
                do {
                    let audioBytes = try await handler(
                        loadedPack,
                        trimmed,
                        language.isoCode,
                        speechRate,
                        voiceId
                    )
                    guard !Task.isCancelled else {
                        self.completeOnce(nil)
                        return
                    }
                    try self.startPlayback(audioData: audioBytes)
                } catch is CancellationError {
                    self.completeOnce(nil)
                } catch {
                    self.completeOnce(error.localizedDescription)
                }
            }
            activeTask = task
            lock.unlock()
            return
        }

        #if canImport(onnxruntime_objc)
        do {
            try ensureNativeOrtSessionsLoaded(for: loadedPack)
        } catch {
            evictSessions()
            completion(error.localizedDescription)
            return
        }
        completion("Bộ tổng hợp âm thanh ONNX chưa gắn pipeline phát âm; chuyển sang giọng hệ thống.")
        #else
        sessionRegistry.evictPack(packId: pack.packId)
        completion("ONNX Runtime iOS chưa được liên kết trong bản dựng này; chuyển sang giọng hệ thống.")
        #endif
    }

    func stop() {
        let taskToCancel: Task<Void, Never>?
        let playerToStop: AVAudioPlayer?
        lock.lock()
        taskToCancel = activeTask
        activeTask = nil
        playerToStop = activePlayer
        activePlayer = nil
        lock.unlock()

        taskToCancel?.cancel()
        playerToStop?.stop()
        completeOnce(nil)
    }

    func evictSessions() {
        stop()
        #if canImport(onnxruntime_objc)
        lock.lock()
        ortSessionsByPackId.removeAll()
        ortEnvironment = nil
        lock.unlock()
        #endif
        sessionRegistry.evictAllSessions()
    }

    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        lock.lock()
        if activePlayer === player {
            activePlayer = nil
        }
        lock.unlock()
        completeOnce(flag ? nil : "Phát âm ONNX bị gián đoạn.")
    }

    func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        lock.lock()
        if activePlayer === player {
            activePlayer = nil
        }
        lock.unlock()
        completeOnce(error?.localizedDescription ?? "Không thể giải mã âm thanh ONNX.")
    }

    private func startPlayback(audioData: Data) throws {
        guard !audioData.isEmpty else {
            throw IosOnnxSpeechManifestError.manifestMalformed("Âm thanh tổng hợp ONNX rỗng.")
        }
        let player = try AVAudioPlayer(data: audioData)
        player.delegate = self
        player.prepareToPlay()
        lock.lock()
        guard activeCompletion != nil else {
            lock.unlock()
            return
        }
        activePlayer = player
        lock.unlock()
        if !player.play() {
            completeOnce("Không thể phát âm thanh ONNX.")
        }
    }

    private func completeOnce(_ errorMessage: String?) {
        let callback: ((String?) -> Void)?
        lock.lock()
        callback = activeCompletion
        activeCompletion = nil
        activeTask = nil
        lock.unlock()
        callback?(errorMessage)
    }

    #if canImport(onnxruntime_objc)
    private func ensureNativeOrtSessionsLoaded(for loadedPack: IosLoadedOnnxSpeechPack) throws {
        lock.lock()
        if ortSessionsByPackId[loadedPack.packId] != nil {
            lock.unlock()
            return
        }
        lock.unlock()

        let env = try ORTEnv(loggingLevel: .warning)
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(2)
        let packDir = URL(fileURLWithPath: loadedPack.directoryPath, isDirectory: true)
        let modelUrls = loadedPack.manifest.resolvedOnnxFileUrls(in: packDir)
        let sessions = try modelUrls.map { url in
            try ORTSession(env: env, modelPath: url.path, sessionOptions: options)
        }
        lock.lock()
        ortEnvironment = env
        ortSessionsByPackId[loadedPack.packId] = sessions
        lock.unlock()
    }
    #endif
}

/// Native iOS ONNX neural ASR bridge behind KMP `CompositeNeuralSpeechRecognizerPort` (ADR-0010).
///
/// Validates extracted pack manifests via `IosOnnxSpeechSessionRegistry`, links optionally against
/// a local `onnxruntime_objc` XCFramework with zero third-party SPM dependencies, evicts sessions
/// on KMP `SpeechMemoryGate` signals and iOS memory warnings, and returns `Unavailable` cleanly
/// when no native ONNX runtime is linked so KMP falls back instantaneously to `SFSpeechRecognizer`.
final class IosNeuralAsrBridgeAdapter: NSObject, IosNeuralAsrBridge {
    let sessionRegistry: IosOnnxSpeechSessionRegistry
    private let transcriptionHandler: IosOnnxAsrTranscriptionHandler?
    private let lock = NSLock()
    private var activeTask: Task<Void, Never>?
    private var activeCompletion: ((SpeechRecognitionResult) -> Void)?
    private var memoryWarningObserver: NSObjectProtocol?
    #if canImport(onnxruntime_objc)
    private var ortEnvironment: ORTEnv?
    private var ortSessionsByPackId: [String: [ORTSession]] = [:]
    #endif

    static var isNativeOnnxRuntimeLinked: Bool {
        #if canImport(onnxruntime_objc)
        return true
        #else
        return false
        #endif
    }

    init(
        sessionRegistry: IosOnnxSpeechSessionRegistry = IosOnnxSpeechSessionRegistry(),
        transcriptionHandler: IosOnnxAsrTranscriptionHandler? = nil
    ) {
        self.sessionRegistry = sessionRegistry
        self.transcriptionHandler = transcriptionHandler
        super.init()
        #if canImport(UIKit) && os(iOS)
        memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.evictSessions()
        }
        #endif
    }

    deinit {
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        evictSessions()
    }

    func listenOnce(
        pack: ResolvedSpeechPack,
        language: LanguageCode,
        languageTag: String,
        onPartial: @escaping (String) -> Void,
        onRmsChanged: @escaping (KotlinFloat) -> Void,
        onComplete: @escaping (SpeechRecognitionResult) -> Void
    ) {
        guard IosOnnxSpeechPackRouter.role(forPackId: pack.packId) == .asr,
              IosOnnxSpeechPackRouter.supportsLanguage(packId: pack.packId, isoCode: language.isoCode) else {
            onComplete(
                SpeechRecognitionResultUnavailable(
                    reason: "Gói nhận dạng giọng nói ONNX không hỗ trợ ngôn ngữ \(language.isoCode)."
                )
            )
            return
        }

        let loadedPack: IosLoadedOnnxSpeechPack
        do {
            loadedPack = try sessionRegistry.loadPack(
                packId: pack.packId,
                directoryPath: pack.directoryPath
            )
        } catch {
            onComplete(SpeechRecognitionResultUnavailable(reason: error.localizedDescription))
            return
        }

        if let handler = transcriptionHandler {
            let previousCompletion: ((SpeechRecognitionResult) -> Void)?
            let previousTask: Task<Void, Never>?
            lock.lock()
            previousCompletion = activeCompletion
            previousTask = activeTask
            activeCompletion = onComplete
            let task = Task.detached(priority: .userInitiated) { [weak self] in
                guard let self else { return }
                do {
                    let transcript = try await handler(
                        loadedPack,
                        language.isoCode,
                        languageTag,
                        onPartial,
                        { rms in onRmsChanged(KotlinFloat(value: rms)) }
                    )
                    guard !Task.isCancelled else {
                        self.completeOnce(SpeechRecognitionResultCancelled.shared)
                        return
                    }
                    let cleaned = transcript?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                    if !cleaned.isEmpty {
                        self.completeOnce(SpeechRecognitionResultTranscript(text: cleaned))
                    } else {
                        self.completeOnce(
                            SpeechRecognitionResultFailed(
                                reason: "Không nghe rõ giọng nói.",
                                shouldFallbackToAudio: true
                            )
                        )
                    }
                } catch is CancellationError {
                    self.completeOnce(SpeechRecognitionResultCancelled.shared)
                } catch {
                    self.completeOnce(
                        SpeechRecognitionResultUnavailable(reason: error.localizedDescription)
                    )
                }
            }
            activeTask = task
            lock.unlock()
            previousTask?.cancel()
            previousCompletion?(SpeechRecognitionResultCancelled.shared)
            return
        }

        #if canImport(onnxruntime_objc)
        do {
            try ensureNativeOrtSessionsLoaded(for: loadedPack)
        } catch {
            evictSessions()
            onComplete(SpeechRecognitionResultUnavailable(reason: error.localizedDescription))
            return
        }
        onComplete(
            SpeechRecognitionResultUnavailable(
                reason: "Bộ nhận dạng giọng nói ONNX chưa gắn pipeline thu âm; chuyển sang nhận dạng hệ thống."
            )
        )
        #else
        sessionRegistry.evictPack(packId: pack.packId)
        onComplete(
            SpeechRecognitionResultUnavailable(
                reason: "ONNX Runtime iOS chưa được liên kết trong bản dựng này; chuyển sang nhận dạng hệ thống."
            )
        )
        #endif
    }

    func stopListening() {
        cancel()
    }

    func cancel() {
        let taskToCancel: Task<Void, Never>?
        lock.lock()
        taskToCancel = activeTask
        activeTask = nil
        lock.unlock()
        taskToCancel?.cancel()
        completeOnce(SpeechRecognitionResultCancelled.shared)
    }

    func evictSessions() {
        cancel()
        #if canImport(onnxruntime_objc)
        lock.lock()
        ortSessionsByPackId.removeAll()
        ortEnvironment = nil
        lock.unlock()
        #endif
        sessionRegistry.evictAllSessions()
    }

    private func completeOnce(_ result: SpeechRecognitionResult) {
        let callback: ((SpeechRecognitionResult) -> Void)?
        lock.lock()
        callback = activeCompletion
        activeCompletion = nil
        activeTask = nil
        lock.unlock()
        callback?(result)
    }

    #if canImport(onnxruntime_objc)
    private func ensureNativeOrtSessionsLoaded(for loadedPack: IosLoadedOnnxSpeechPack) throws {
        lock.lock()
        if ortSessionsByPackId[loadedPack.packId] != nil {
            lock.unlock()
            return
        }
        lock.unlock()

        let env = try ORTEnv(loggingLevel: .warning)
        let options = try ORTSessionOptions()
        try options.setIntraOpNumThreads(2)
        let packDir = URL(fileURLWithPath: loadedPack.directoryPath, isDirectory: true)
        let modelUrls = loadedPack.manifest.resolvedOnnxFileUrls(in: packDir)
        let sessions = try modelUrls.map { url in
            try ORTSession(env: env, modelPath: url.path, sessionOptions: options)
        }
        lock.lock()
        ortEnvironment = env
        ortSessionsByPackId[loadedPack.packId] = sessions
        lock.unlock()
    }
    #endif
}
