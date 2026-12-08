import Foundation
#if canImport(UIKit)
import UIKit
#endif
#if canImport(onnxruntime_objc)
import onnxruntime_objc
#endif
import WordwayShared

/// Shared native ONNX Runtime (`onnxruntime_objc`) session lifecycle and iOS memory-warning
/// coordinator reused by both TTS and ASR bridges (ADR-0010).
private final class IosNativeOrtSessionSupport {
    private let lock = NSLock()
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

    init(onMemoryWarning: @escaping () -> Void) {
        #if canImport(UIKit) && os(iOS)
        memoryWarningObserver = NotificationCenter.default.addObserver(
            forName: UIApplication.didReceiveMemoryWarningNotification,
            object: nil,
            queue: nil
        ) { _ in
            onMemoryWarning()
        }
        #endif
    }

    deinit {
        if let observer = memoryWarningObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        evictAll()
    }

    #if canImport(onnxruntime_objc)
    func ensureNativeOrtSessionsLoaded(for loadedPack: IosLoadedOnnxSpeechPack) throws {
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

    func evictPack(packId: String) {
        #if canImport(onnxruntime_objc)
        lock.lock()
        ortSessionsByPackId.removeValue(forKey: packId)
        if ortSessionsByPackId.isEmpty {
            ortEnvironment = nil
        }
        lock.unlock()
        #else
        _ = packId
        #endif
    }

    func evictAll() {
        #if canImport(onnxruntime_objc)
        lock.lock()
        ortSessionsByPackId.removeAll()
        ortEnvironment = nil
        lock.unlock()
        #endif
    }
}

/// Native iOS ONNX neural TTS bridge behind KMP `CompositeNeuralTextToSpeechPort` (ADR-0010).
///
/// KMP `OnnxSpeechPackRouter` owns all pack/language routing policy (`ADR-0001`). This bridge
/// validates extracted pack manifests via `IosOnnxSpeechSessionRegistry`, links optionally against
/// a local `onnxruntime_objc` XCFramework with zero third-party SPM dependencies, evicts sessions
/// immediately on unavailable/error outcomes, KMP `SpeechMemoryGate` signals, or iOS memory
/// warnings, and returns cleanly so KMP falls back instantaneously to `AVSpeechSynthesizer`.
final class IosNeuralTtsBridgeAdapter: NSObject, IosNeuralTtsBridge {
    let sessionRegistry: IosOnnxSpeechSessionRegistry
    private var ortSupport: IosNativeOrtSessionSupport?

    static var isNativeOnnxRuntimeLinked: Bool {
        IosNativeOrtSessionSupport.isNativeOnnxRuntimeLinked
    }

    init(sessionRegistry: IosOnnxSpeechSessionRegistry = IosOnnxSpeechSessionRegistry()) {
        self.sessionRegistry = sessionRegistry
        super.init()
        self.ortSupport = IosNativeOrtSessionSupport { [weak self] in
            self?.evictSessions()
        }
    }

    deinit {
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

        let loadedPack: IosLoadedOnnxSpeechPack
        do {
            loadedPack = try sessionRegistry.loadPack(
                packId: pack.packId,
                directoryPath: pack.directoryPath
            )
        } catch {
            evictPack(packId: pack.packId)
            completion(error.localizedDescription)
            return
        }

        #if canImport(onnxruntime_objc)
        do {
            try ortSupport?.ensureNativeOrtSessionsLoaded(for: loadedPack)
        } catch {
            evictPack(packId: pack.packId)
            completion(error.localizedDescription)
            return
        }
        evictPack(packId: pack.packId)
        completion("Bộ tổng hợp âm thanh ONNX chưa gắn pipeline phát âm; chuyển sang giọng hệ thống.")
        #else
        evictPack(packId: pack.packId)
        completion("ONNX Runtime iOS chưa được liên kết trong bản dựng này; chuyển sang giọng hệ thống.")
        #endif
    }

    func stop() {}

    func evictSessions() {
        ortSupport?.evictAll()
        sessionRegistry.evictAllSessions()
    }

    private func evictPack(packId: String) {
        ortSupport?.evictPack(packId: packId)
        sessionRegistry.evictPack(packId: packId)
    }
}

/// Native iOS ONNX neural ASR bridge behind KMP `CompositeNeuralSpeechRecognizerPort` (ADR-0010).
///
/// KMP `OnnxSpeechPackRouter` owns all pack/language routing policy (`ADR-0001`). This bridge
/// validates extracted pack manifests via `IosOnnxSpeechSessionRegistry`, links optionally against
/// a local `onnxruntime_objc` XCFramework with zero third-party SPM dependencies, evicts sessions
/// immediately on unavailable/error outcomes, KMP `SpeechMemoryGate` signals, or iOS memory
/// warnings, and returns `Unavailable` cleanly so KMP falls back instantaneously to
/// `SFSpeechRecognizer`.
final class IosNeuralAsrBridgeAdapter: NSObject, IosNeuralAsrBridge {
    let sessionRegistry: IosOnnxSpeechSessionRegistry
    private var ortSupport: IosNativeOrtSessionSupport?

    static var isNativeOnnxRuntimeLinked: Bool {
        IosNativeOrtSessionSupport.isNativeOnnxRuntimeLinked
    }

    init(sessionRegistry: IosOnnxSpeechSessionRegistry = IosOnnxSpeechSessionRegistry()) {
        self.sessionRegistry = sessionRegistry
        super.init()
        self.ortSupport = IosNativeOrtSessionSupport { [weak self] in
            self?.evictSessions()
        }
    }

    deinit {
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
        let loadedPack: IosLoadedOnnxSpeechPack
        do {
            loadedPack = try sessionRegistry.loadPack(
                packId: pack.packId,
                directoryPath: pack.directoryPath
            )
        } catch {
            evictPack(packId: pack.packId)
            onComplete(SpeechRecognitionResultUnavailable(reason: error.localizedDescription))
            return
        }

        #if canImport(onnxruntime_objc)
        do {
            try ortSupport?.ensureNativeOrtSessionsLoaded(for: loadedPack)
        } catch {
            evictPack(packId: pack.packId)
            onComplete(SpeechRecognitionResultUnavailable(reason: error.localizedDescription))
            return
        }
        evictPack(packId: pack.packId)
        onComplete(
            SpeechRecognitionResultUnavailable(
                reason: "Bộ nhận dạng giọng nói ONNX chưa gắn pipeline thu âm; chuyển sang nhận dạng hệ thống."
            )
        )
        #else
        evictPack(packId: pack.packId)
        onComplete(
            SpeechRecognitionResultUnavailable(
                reason: "ONNX Runtime iOS chưa được liên kết trong bản dựng này; chuyển sang nhận dạng hệ thống."
            )
        )
        #endif
    }

    func stopListening() {}

    func cancel() {}

    func evictSessions() {
        ortSupport?.evictAll()
        sessionRegistry.evictAllSessions()
    }

    private func evictPack(packId: String) {
        ortSupport?.evictPack(packId: packId)
        sessionRegistry.evictPack(packId: packId)
    }
}
