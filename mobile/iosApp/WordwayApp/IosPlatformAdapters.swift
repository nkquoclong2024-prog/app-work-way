import AVFoundation
#if canImport(CoreImage)
import CoreImage
#endif
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(DeviceCheck)
import DeviceCheck
#endif
import Foundation
#if canImport(Network)
import Network
#endif
import Observation
#if canImport(Speech)
import Speech
#endif
#if canImport(UIKit)
import UIKit
#endif
#if canImport(Vision)
import Vision
#endif
#if canImport(Darwin)
import Darwin
#endif
import WordwayShared

/// Probes real iOS hardware capabilities including Jetsam per-process memory headroom
/// (`os_proc_available_memory`) for KMP `DeviceTierClassifier` (PRD F-32, F-33, ADR-0002).
final class IosDeviceCapabilityProbe {
    func probe(benchmarkLatencyMs: KotlinLong? = nil) -> DeviceCapabilities {
        let bytesPerMb: UInt64 = 1024 * 1024
        let totalRamMb = Int32(ProcessInfo.processInfo.physicalMemory / bytesPerMb)
        let jetsamHeadroomMb = Int32(Self.availableJetsamMemoryBytes() / bytesPerMb)
        let freeStorageMb = Int64(Self.availableStorageBytes() / bytesPerMb)
        let osVersion = Int32(ProcessInfo.processInfo.operatingSystemVersion.majorVersion)

        return DeviceCapabilities(
            os: PlatformOs.ios,
            totalRamMb: totalRamMb,
            availableMemoryMb: jetsamHeadroomMb,
            freeStorageMb: freeStorageMb,
            hasNpuOrNeuralEngine: true,
            osMajorVersion: osVersion,
            benchmarkLatencyMs: benchmarkLatencyMs
        )
    }

    private static func availableJetsamMemoryBytes() -> UInt64 {
        #if os(iOS)
        return UInt64(os_proc_available_memory())
        #else
        return ProcessInfo.processInfo.physicalMemory / 2
        #endif
    }

    private static func availableStorageBytes() -> UInt64 {
        let homeUrl = URL(fileURLWithPath: NSHomeDirectory())
        let values = try? homeUrl.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        if let bytes = values?.volumeAvailableCapacityForImportantUsage, bytes > 0 {
            return UInt64(bytes)
        }
        return 0
    }
}

/// Native iOS `AVSpeechSynthesizer` TTS bridge satisfying KMP `IosTextToSpeechBridge` (PRD F-16..F-20, EC-09).
final class IosTextToSpeechAdapter: NSObject, IosTextToSpeechBridge, AVSpeechSynthesizerDelegate {
    private let synthesizer = AVSpeechSynthesizer()
    private let synthesizerQueue = DispatchQueue(label: "com.wordway.ios.tts.serial")
    private let lock = NSLock()
    private var activeGeneration: UInt64 = 0
    private var pendingCompletions: [ObjectIdentifier: () -> Void] = [:]
    var autoPlay: Bool = true
    private var _missingVoiceWarnings: [String] = []
    var missingVoiceWarnings: [String] {
        get {
            lock.lock()
            defer { lock.unlock() }
            return _missingVoiceWarnings
        }
        set {
            lock.lock()
            defer { lock.unlock() }
            _missingVoiceWarnings = newValue
        }
    }

    override init() {
        super.init()
        synthesizer.delegate = self
    }

    func hasVoice(for language: LanguageCode) -> Bool {
        AVSpeechSynthesisVoice(language: bcp47Tag(for: language)) != nil
    }

    func hasVoiceFor(language: LanguageCode) -> Bool {
        hasVoice(for: language)
    }

    private func claimNextGenerationAndDrain() -> (generation: UInt64, staleCallbacks: [() -> Void]) {
        lock.lock()
        activeGeneration &+= 1
        let gen = activeGeneration
        let callbacks = Array(pendingCompletions.values)
        pendingCompletions.removeAll()
        lock.unlock()
        return (gen, callbacks)
    }

    func speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
        completion: @escaping () -> Void
    ) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            completion()
            return
        }

        let (myGeneration, staleCallbacks) = claimNextGenerationAndDrain()
        staleCallbacks.forEach { $0() }

        let tag = bcp47Tag(for: language)
        let utterance = AVSpeechUtterance(string: trimmed)
        if let voiceId, !voiceId.isEmpty, let matched = AVSpeechSynthesisVoice(identifier: voiceId) {
            utterance.voice = matched
        } else {
            utterance.voice = AVSpeechSynthesisVoice(language: tag)
        }
        // Single standard 1.0x playback rate across Wordway (ADR-0015).
        utterance.rate = AVSpeechUtteranceDefaultSpeechRate
        let key = ObjectIdentifier(utterance)

        synthesizerQueue.async { [weak self] in
            guard let self else {
                completion()
                return
            }
            self.synthesizer.stopSpeaking(at: .immediate)
            self.lock.lock()
            guard self.activeGeneration == myGeneration else {
                self.lock.unlock()
                completion()
                return
            }
            self.pendingCompletions[key] = completion
            self.lock.unlock()
            self.synthesizer.speak(utterance)
        }
    }

    func speak(text: String, language: LanguageCode) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let (myGeneration, staleCallbacks) = claimNextGenerationAndDrain()
        staleCallbacks.forEach { $0() }

        synthesizerQueue.async { [weak self] in
            guard let self else { return }
            self.synthesizer.stopSpeaking(at: .immediate)
            self.lock.lock()
            let stillCurrent = self.activeGeneration == myGeneration
            self.lock.unlock()
            guard stillCurrent else { return }
            self.enqueueUtteranceOnSerialQueue(trimmed, language: language)
        }
    }

    func speakResponse(_ response: Response) {
        let (myGeneration, staleCallbacks) = claimNextGenerationAndDrain()
        staleCallbacks.forEach { $0() }
        let segments = response.segments
        synthesizerQueue.async { [weak self] in
            guard let self else { return }
            self.synthesizer.stopSpeaking(at: .immediate)
            self.lock.lock()
            let stillCurrent = self.activeGeneration == myGeneration
            self.lock.unlock()
            guard stillCurrent else { return }
            for segment in segments {
                self.enqueueUtteranceOnSerialQueue(segment.text, language: segment.lang)
            }
        }
    }

    func speakWordByWord(text: String, language: LanguageCode) {
        let (myGeneration, staleCallbacks) = claimNextGenerationAndDrain()
        staleCallbacks.forEach { $0() }
        let tokens = text.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        synthesizerQueue.async { [weak self] in
            guard let self else { return }
            self.synthesizer.stopSpeaking(at: .immediate)
            self.lock.lock()
            let stillCurrent = self.activeGeneration == myGeneration
            self.lock.unlock()
            guard stillCurrent else { return }
            for token in tokens {
                self.enqueueUtteranceOnSerialQueue(token, language: language)
            }
        }
    }

    func stop() {
        let (_, callbacks) = claimNextGenerationAndDrain()
        callbacks.forEach { $0() }
        synthesizerQueue.async { [weak self] in
            self?.synthesizer.stopSpeaking(at: .immediate)
        }
    }

    private func enqueueUtteranceOnSerialQueue(_ rawText: String, language: LanguageCode) {
        let trimmed = rawText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let tag = bcp47Tag(for: language)
        if AVSpeechSynthesisVoice(language: tag) == nil {
            let langName = WordwayDisplayLabels.shared.languageNameVi(language: language)
            let warning = "Thiết bị chưa có giọng đọc cho \(langName); đang dùng giọng mặc định."
            lock.lock()
            if !_missingVoiceWarnings.contains(warning) {
                _missingVoiceWarnings.append(warning)
            }
            lock.unlock()
        }

        let utterance = AVSpeechUtterance(string: trimmed)
        utterance.voice = AVSpeechSynthesisVoice(language: tag)
        utterance.rate = AVSpeechUtteranceDefaultSpeechRate
        synthesizer.speak(utterance)
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        finishUtterance(utterance)
    }

    func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        finishUtterance(utterance)
    }

    private func finishUtterance(_ utterance: AVSpeechUtterance) {
        let key = ObjectIdentifier(utterance)
        lock.lock()
        let callback = pendingCompletions.removeValue(forKey: key)
        lock.unlock()
        callback?()
    }

    private func bcp47Tag(for language: LanguageCode) -> String {
        switch language {
        case .vi: return "vi-VN"
        case .en: return "en-US"
        case .ja: return "ja-JP"
        case .ko: return "ko-KR"
        case .zh: return "zh-CN"
        case .fr: return "fr-FR"
        default: return "en-US"
        }
    }
}

/// Thin iOS Vision cutout bridge for KMP `ObjectCutoutPort`.
final class IosObjectCutoutAdapter: NSObject, IosObjectCutoutBridge {
    func segmentToSticker(
        sourcePhotoUri: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        batterySaver: Bool,
        completion: @escaping (String?) -> Void
    ) {
        Task {
            let uri = await IosMagicTouchStickerProcessor.segmentToSticker(
                sourceUriString: sourcePhotoUri,
                tapNormalizedX: CGFloat(tapNormalizedX),
                tapNormalizedY: CGFloat(tapNormalizedY),
                batterySaver: batterySaver
            )
            completion(uri)
        }
    }
}

/// Thin iOS `NWPathMonitor` bridge for KMP `ConnectivityPort`.
final class IosConnectivityAdapter: NSObject, IosConnectivityBridge {
    private let lock = NSLock()
    private var offlineFlag: Bool = false
    #if canImport(Network)
    private let monitor = NWPathMonitor()
    private let queue = DispatchQueue(label: "com.wordway.ios.connectivity")
    #endif

    override init() {
        super.init()
        #if canImport(Network)
        monitor.pathUpdateHandler = { [weak self] path in
            guard let self else { return }
            self.lock.lock()
            self.offlineFlag = path.status != .satisfied
            self.lock.unlock()
        }
        monitor.start(queue: queue)
        #endif
    }

    deinit {
        #if canImport(Network)
        monitor.cancel()
        #endif
    }

    func isOffline() -> Bool {
        lock.lock()
        let current = offlineFlag
        lock.unlock()
        return current
    }
}

/// Centralized backup-excluded cache directories and bounded pruning for transient iOS media
/// (camera captures, object crops, stickers, blurred Moment uploads, and voice recordings)
/// to comply with Apple App Store Review Guideline 2.23.
enum IosMediaStorage {
    static let maxPhotoFiles: Int = 200
    static let photoTtlSeconds: TimeInterval = 30 * 24 * 60 * 60
    static let maxMomentPhotoFiles: Int = 30
    static let momentPhotoTtlSeconds: TimeInterval = 24 * 60 * 60
    static let maxAudioFiles: Int = 20
    static let audioTtlSeconds: TimeInterval = 24 * 60 * 60

    static func excludeFromBackup(_ url: URL) throws {
        var mutableUrl = url
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try mutableUrl.setResourceValues(values)
    }

    static func excludeFromBackupBestEffort(_ url: URL) {
        try? excludeFromBackup(url)
    }

    static func photosDirectory() throws -> URL {
        let base = cachesMediaRoot()
        let dir = base.appendingPathComponent("photos", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        excludeFromBackupBestEffort(base)
        excludeFromBackupBestEffort(dir)
        return dir
    }

    static func momentsPhotosDirectory() throws -> URL {
        let base = cachesMediaRoot()
        let dir = base.appendingPathComponent("moments_photos", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        excludeFromBackupBestEffort(base)
        excludeFromBackupBestEffort(dir)
        return dir
    }

    static func audioCapturesDirectory() throws -> URL {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("audio_captures", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        excludeFromBackupBestEffort(dir)
        return dir
    }

    static func pruneDirectory(_ dir: URL, maxFiles: Int, maxAgeSeconds: TimeInterval) {
        let fm = FileManager.default
        guard let urls = try? fm.contentsOfDirectory(
            at: dir,
            includingPropertiesForKeys: [.contentModificationDateKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else {
            return
        }
        let cutoff = Date().addingTimeInterval(-maxAgeSeconds)
        var surviving: [(url: URL, modified: Date)] = []

        for url in urls {
            let values = try? url.resourceValues(forKeys: [.contentModificationDateKey, .isRegularFileKey])
            guard values?.isRegularFile != false else { continue }
            let modified = values?.contentModificationDate ?? .distantPast
            if modified < cutoff {
                try? fm.removeItem(at: url)
            } else {
                surviving.append((url: url, modified: modified))
            }
        }

        guard surviving.count > maxFiles else { return }
        surviving.sort { $0.modified < $1.modified }
        let overflow = surviving.count - maxFiles
        for item in surviving.prefix(overflow) {
            try? fm.removeItem(at: item.url)
        }
    }

    private static func cachesMediaRoot() -> URL {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return caches.appendingPathComponent("wordway_media", isDirectory: true)
    }
}

#if canImport(UIKit)
/// Compresses photos on-device to <= 1080px long edge (<= 720px under BatterySaver F-31)
/// and strips EXIF/GPS metadata by re-encoding fresh JPEG data (PRD F-22).
enum IosPhotoCompressor {
    static let defaultMaxLongEdgePx: CGFloat = 1080
    static let batterySaverLongEdgePx: CGFloat = 720

    static func compressAndStripExif(image: UIImage, batterySaver: Bool = false) -> URL? {
        let maxEdge = batterySaver ? batterySaverLongEdgePx : defaultMaxLongEdgePx
        let targetSize = computeTargetSize(size: image.size, maxLongEdge: maxEdge)
        let renderer = UIGraphicsImageRenderer(size: targetSize)
        let resized = renderer.image { _ in
            image.draw(in: CGRect(origin: .zero, size: targetSize))
        }
        guard let data = resized.jpegData(compressionQuality: 0.82) else { return nil }

        do {
            let dir = try IosMediaStorage.photosDirectory()
            let destination = dir.appendingPathComponent("photo-\(UUID().uuidString).jpg")
            try data.write(to: destination, options: .atomic)
            IosMediaStorage.excludeFromBackupBestEffort(destination)
            IosAsyncImageCache.shared.store(image: resized, uriString: destination.absoluteString)
            IosMediaStorage.pruneDirectory(
                dir,
                maxFiles: IosMediaStorage.maxPhotoFiles,
                maxAgeSeconds: IosMediaStorage.photoTtlSeconds
            )
            return destination
        } catch {
            return nil
        }
    }

    static func computeTargetSize(size: CGSize, maxLongEdge: CGFloat) -> CGSize {
        let longEdge = max(size.width, size.height)
        guard longEdge > maxLongEdge, longEdge > 0 else { return size }
        let scale = maxLongEdge / longEdge
        return CGSize(
            width: max(1, (size.width * scale).rounded()),
            height: max(1, (size.height * scale).rounded())
        )
    }

    struct SpotlightStickerSource {
        let url: URL
        let tapNormalizedX: CGFloat
        let tapNormalizedY: CGFloat
    }

    private static func renderCroppedImage(
        image: UIImage,
        originX: CGFloat,
        originY: CGFloat,
        scale: CGFloat,
        outputSize: CGSize
    ) -> UIImage {
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1.0
        let renderer = UIGraphicsImageRenderer(size: outputSize, format: format)
        return renderer.image { _ in
            image.draw(
                in: CGRect(
                    x: -originX * scale,
                    y: -originY * scale,
                    width: image.size.width * scale,
                    height: image.size.height * scale
                )
            )
        }
    }

    /// Crops a clean 1:1 EXIF-stripped object photo centered around `(centerX, centerY, zoom)`.
    static func cropSquareObjectPhoto(
        sourceUrl: URL,
        centerX: CGFloat = 0.5,
        centerY: CGFloat = 0.5,
        zoom: CGFloat = 1.45,
        batterySaver: Bool = false
    ) -> URL? {
        guard let image = UIImage(contentsOfFile: sourceUrl.path) else { return nil }
        let clampedZoom = max(1.0, min(4.0, zoom))
        let shortEdge = min(image.size.width, image.size.height)
        let cropSide = max(1, shortEdge / clampedZoom)
        let cx = max(0, min(1, centerX)) * image.size.width
        let cy = max(0, min(1, centerY)) * image.size.height
        let originX = max(0, min(image.size.width - cropSide, cx - cropSide / 2.0))
        let originY = max(0, min(image.size.height - cropSide, cy - cropSide / 2.0))
        let outputSide = min(batterySaver ? batterySaverLongEdgePx : 960, cropSide)
        let scale = outputSide / cropSide
        let cropped = renderCroppedImage(
            image: image,
            originX: originX,
            originY: originY,
            scale: scale,
            outputSize: CGSize(width: outputSide, height: outputSide)
        )
        guard let data = cropped.jpegData(compressionQuality: 0.88) else { return nil }
        do {
            let dir = try IosMediaStorage.photosDirectory()
            let destination = dir.appendingPathComponent("card-obj-\(UUID().uuidString).jpg")
            try data.write(to: destination, options: .atomic)
            IosMediaStorage.excludeFromBackupBestEffort(destination)
            IosAsyncImageCache.shared.store(image: cropped, uriString: destination.absoluteString)
            IosMediaStorage.pruneDirectory(
                dir,
                maxFiles: IosMediaStorage.maxPhotoFiles,
                maxAgeSeconds: IosMediaStorage.photoTtlSeconds
            )
            return destination
        } catch {
            return nil
        }
    }

    /// Pre-crops the zoomed spotlight region (+25% context margin) into a temporary upright JPEG
    /// for focused Vision foreground segmentation (`ADR-0015`). Caller must delete the returned URL.
    static func cropSpotlightForSticker(
        sourceUrl: URL,
        centerX: CGFloat,
        centerY: CGFloat,
        zoom: CGFloat,
        contextMargin: CGFloat = 0.25
    ) -> SpotlightStickerSource? {
        guard let image = UIImage(contentsOfFile: sourceUrl.path) else { return nil }
        let clampedZoom = max(1.0, min(4.0, zoom))
        let imgW = max(1, image.size.width)
        let imgH = max(1, image.size.height)
        let shortEdge = min(imgW, imgH)
        let spotlightSide = max(1, shortEdge / clampedZoom)
        let expandedSide = spotlightSide * (1.0 + max(0, contextMargin))
        let cropW = min(imgW, expandedSide)
        let cropH = min(imgH, expandedSide)
        let cx = max(0, min(1, centerX)) * imgW
        let cy = max(0, min(1, centerY)) * imgH
        let originX = max(0, min(imgW - cropW, cx - cropW * 0.5))
        let originY = max(0, min(imgH - cropH, cy - cropH * 0.5))

        let maxOutEdge: CGFloat = 1280
        let longCropEdge = max(cropW, cropH)
        let scale = longCropEdge > maxOutEdge ? (maxOutEdge / longCropEdge) : 1.0
        let outW = max(1, (cropW * scale).rounded())
        let outH = max(1, (cropH * scale).rounded())
        let cropped = renderCroppedImage(
            image: image,
            originX: originX,
            originY: originY,
            scale: scale,
            outputSize: CGSize(width: outW, height: outH)
        )
        guard let data = cropped.jpegData(compressionQuality: 0.92) else { return nil }
        let tempUrl = FileManager.default.temporaryDirectory
            .appendingPathComponent("wordway-spotlight-\(UUID().uuidString).jpg")
        do {
            try data.write(to: tempUrl, options: .atomic)
            let mappedTapX = max(0.05, min(0.95, (cx - originX) / max(1, cropW)))
            let mappedTapY = max(0.05, min(0.95, (cy - originY) / max(1, cropH)))
            return SpotlightStickerSource(
                url: tempUrl,
                tapNormalizedX: mappedTapX,
                tapNormalizedY: mappedTapY
            )
        } catch {
            NSLog("[WordwaySticker] Failed writing spotlight pre-crop temp JPEG: %@", error.localizedDescription)
            return nil
        }
    }
}
#endif

enum IosAudioAvailabilityState: Equatable {
    case ready
    case permissionRequired
    case denied
    case unavailable
}

struct IosAudioRecordingResult {
    let audioUri: String?
    let durationMs: Int64
    let usedLiveMic: Bool
    let peakAmplitude: Float
}

/// Shared `AVAudioSession` restoration helper so microphone recording and speech recognition
/// cleanly hand the audio session back to `.ambient` playback for SFX and BGM.
enum IosAudioSessionHelper {
    static func restoreAmbientPlaybackCategory() {
        #if os(iOS)
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.ambient, options: [.mixWithOthers])
        try? session.setActive(true)
        #endif
    }
}

/// Real iOS `AVAudioRecorder` + `AVAudioSession` voice capture into temporary cache directory
/// with live decibel metering and crash-free fallback on Simulator or denied mic permission.
@MainActor
@Observable
final class IosAudioRecorderAdapter: NSObject {
    var availability: IosAudioAvailabilityState = .unavailable
    var isRecording: Bool = false
    var normalizedLevel: Float = 0

    @ObservationIgnored private var recorder: AVAudioRecorder?
    @ObservationIgnored private var meterTimer: Timer?
    @ObservationIgnored private var recordingUrl: URL?
    @ObservationIgnored private var startedAt: Date?
    @ObservationIgnored private var peakLevel: Float = 0

    override init() {
        super.init()
        refreshAvailability()
    }

    func refreshAvailability() {
        #if os(iOS) && !targetEnvironment(simulator)
        switch AVAudioSession.sharedInstance().recordPermission {
        case .granted:
            availability = .ready
        case .undetermined:
            availability = .permissionRequired
        case .denied:
            availability = .denied
        @unknown default:
            availability = .unavailable
        }
        #else
        availability = .unavailable
        #endif
    }

    func requestPermission(completion: @escaping (Bool) -> Void = { _ in }) {
        #if os(iOS) && !targetEnvironment(simulator)
        AVAudioSession.sharedInstance().requestRecordPermission { [weak self] granted in
            Task { @MainActor [weak self] in
                self?.availability = granted ? .ready : .denied
                completion(granted)
            }
        }
        #else
        availability = .unavailable
        completion(false)
        #endif
    }

    func startRecording() -> Bool {
        #if os(iOS) && !targetEnvironment(simulator)
        refreshAvailability()
        guard availability == .ready else { return false }
        if isRecording { return true }

        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)

            let dir = try IosMediaStorage.audioCapturesDirectory()
            IosMediaStorage.pruneDirectory(
                dir,
                maxFiles: IosMediaStorage.maxAudioFiles,
                maxAgeSeconds: IosMediaStorage.audioTtlSeconds
            )
            let fileUrl = dir.appendingPathComponent("voice-\(UUID().uuidString).wav")

            let settings: [String: Any] = [
                AVFormatIDKey: Int(kAudioFormatLinearPCM),
                AVSampleRateKey: 16_000.0,
                AVNumberOfChannelsKey: 1,
                AVLinearPCMBitDepthKey: 16,
                AVLinearPCMIsFloatKey: false,
                AVLinearPCMIsBigEndianKey: false
            ]

            let audioRecorder = try AVAudioRecorder(url: fileUrl, settings: settings)
            audioRecorder.isMeteringEnabled = true
            guard audioRecorder.record() else {
                return false
            }

            recorder = audioRecorder
            recordingUrl = fileUrl
            startedAt = Date()
            peakLevel = 0
            normalizedLevel = 0
            isRecording = true

            meterTimer?.invalidate()
            meterTimer = Timer.scheduledTimer(withTimeInterval: 0.08, repeats: true) { [weak self] _ in
                Task { @MainActor [weak self] in
                    self?.sampleMeterLevel()
                }
            }
            return true
        } catch {
            cancelAndRelease()
            return false
        }
        #else
        return false
        #endif
    }

    func stopRecording() -> IosAudioRecordingResult {
        let elapsedMs = startedAt.map { Int64(max(0, Date().timeIntervalSince($0) * 1000)) } ?? 0
        let peak = peakLevel
        let url = recordingUrl
        let wasActive = isRecording

        meterTimer?.invalidate()
        meterTimer = nil
        recorder?.stop()
        recorder = nil
        recordingUrl = nil
        startedAt = nil
        isRecording = false
        normalizedLevel = 0
        peakLevel = 0

        if wasActive {
            IosAudioSessionHelper.restoreAmbientPlaybackCategory()
        }

        guard wasActive, let finalUrl = url, FileManager.default.fileExists(atPath: finalUrl.path) else {
            return IosAudioRecordingResult(
                audioUri: nil,
                durationMs: elapsedMs,
                usedLiveMic: false,
                peakAmplitude: 0
            )
        }
        return IosAudioRecordingResult(
            audioUri: finalUrl.absoluteString,
            durationMs: elapsedMs,
            usedLiveMic: true,
            peakAmplitude: peak
        )
    }

    func cancelAndRelease() {
        let wasActive = isRecording || recorder != nil
        meterTimer?.invalidate()
        meterTimer = nil
        recorder?.stop()
        recorder = nil
        if let url = recordingUrl {
            try? FileManager.default.removeItem(at: url)
        }
        recordingUrl = nil
        startedAt = nil
        isRecording = false
        normalizedLevel = 0
        peakLevel = 0
        if wasActive {
            IosAudioSessionHelper.restoreAmbientPlaybackCategory()
        }
    }

    private func sampleMeterLevel() {
        guard let recorder, recorder.isRecording else { return }
        recorder.updateMeters()
        let decibels = recorder.averagePower(forChannel: 0)
        // Map [-55 dB ... -5 dB] linearly into [0 ... 1].
        let normalized = max(0, min(1, (decibels + 55.0) / 50.0))
        normalizedLevel = normalized
        if normalized > peakLevel {
            peakLevel = normalized
        }
    }
}

enum IosPrivacyBlurError: Error {
    case sourcePhotoMissing
    case imageDecodeFailed
    case visionDetectionFailed(Error)
    case coreImageBlurFailed
    case outputEncodingFailed
    case diskWriteFailed(Error)
    case platformUnsupported

    var userMessageVi: String {
        switch self {
        case .sourcePhotoMissing:
            return "Không tìm thấy ảnh gốc trên máy để xử lý bảo mật. Hãy chọn thẻ có ảnh chụp thật."
        case .imageDecodeFailed,
             .visionDetectionFailed,
             .coreImageBlurFailed,
             .outputEncodingFailed,
             .diskWriteFailed,
             .platformUnsupported:
            return "Không thể xử lý làm mờ khuôn mặt & biển số cho ảnh này. Đã dừng gửi để bảo vệ quyền riêng tư."
        }
    }
}

struct IosPrivacyBlurResult {
    let payload: SquarePhotoPayload
    let facesDetected: Int
    let platesDetected: Int
    let totalRegionsBlurred: Int
}

/// Fail-closed on-device Apple Vision (`VNDetectFaceRectanglesRequest` + lower-frame rectangular
/// plate heuristic) + CoreImage `CIPixellate` / `CIGaussianBlur` masking before Moments upload.
/// Runs entirely off the main thread and writes ephemeral payloads to backup-excluded `Caches/`.
enum IosPrivacyBlurProcessor {
    private static let minSquareSidePx: CGFloat = 256
    private static let maxSquareSidePx: CGFloat = 1080

    static func prepareSquareMomentPhoto(
        sourceUriString: String?,
        applyPrivacyBlur: Bool = true
    ) async throws -> IosPrivacyBlurResult {
        #if canImport(UIKit) && canImport(CoreImage) && canImport(Vision)
        return try await Task.detached(priority: .userInitiated) {
            guard let sourceImage = loadLocalImage(uriString: sourceUriString) else {
                throw IosPrivacyBlurError.sourcePhotoMissing
            }

            let squareImage = centerCropSquare(image: sourceImage)
            guard let cgImage = squareImage.cgImage else {
                throw IosPrivacyBlurError.imageDecodeFailed
            }

            let imgWidth = CGFloat(cgImage.width)
            let imgHeight = CGFloat(cgImage.height)
            var facesCount = 0
            var platesCount = 0
            var blurredRegions: [CGRect] = []
            var finalImage = squareImage

            if applyPrivacyBlur {
                let detected = try detectSensitiveRegions(
                    cgImage: cgImage,
                    width: imgWidth,
                    height: imgHeight
                )
                facesCount = detected.faces
                platesCount = detected.plates
                blurredRegions = detected.regions
                if !blurredRegions.isEmpty {
                    finalImage = try applyCoreImageBlur(to: cgImage, regions: blurredRegions)
                }
            }

            guard let jpegData = finalImage.jpegData(compressionQuality: 0.82), !jpegData.isEmpty else {
                throw IosPrivacyBlurError.outputEncodingFailed
            }

            let outUrl: URL
            do {
                let dir = try IosMediaStorage.momentsPhotosDirectory()
                let destination = dir.appendingPathComponent("moment-blur-\(UUID().uuidString).jpg")
                try jpegData.write(to: destination, options: .atomic)
                IosMediaStorage.excludeFromBackupBestEffort(destination)
                IosMediaStorage.pruneDirectory(
                    dir,
                    maxFiles: IosMediaStorage.maxMomentPhotoFiles,
                    maxAgeSeconds: IosMediaStorage.momentPhotoTtlSeconds
                )
                outUrl = destination
            } catch {
                throw IosPrivacyBlurError.diskWriteFailed(error)
            }

            let sidePx = Int32(finalImage.size.width.rounded())
            let payload = SquarePhotoPayload(
                localUri: outUrl.absoluteString,
                contentType: "image/jpeg",
                widthPx: sidePx,
                heightPx: sidePx,
                byteSize: Int32(jpegData.count),
                sha256: sha256Hex(data: jpegData),
                exifStripped: true,
                facePlateBlurApplied: applyPrivacyBlur,
                photoBytes: Self.kotlinByteArray(from: jpegData)
            )
            return IosPrivacyBlurResult(
                payload: payload,
                facesDetected: facesCount,
                platesDetected: platesCount,
                totalRegionsBlurred: blurredRegions.count
            )
        }.value
        #else
        throw IosPrivacyBlurError.platformUnsupported
        #endif
    }

    private static func kotlinByteArray(from data: Data) -> KotlinByteArray {
        let kotlinBytes = KotlinByteArray(size: Int32(data.count))
        for (index, byte) in data.enumerated() {
            kotlinBytes.set(index: Int32(index), value: Int8(bitPattern: byte))
        }
        return kotlinBytes
    }

    private static func sha256Hex(data: Data) -> String {
        #if canImport(CryptoKit)
        let digest = SHA256.hash(data: data)
        return digest.map { String(format: "%02x", $0) }.joined()
        #else
        return String(repeating: "a", count: 64)
        #endif
    }

    #if canImport(UIKit) && canImport(CoreImage) && canImport(Vision)
    private static func loadLocalImage(uriString: String?) -> UIImage? {
        guard let uriString, !uriString.isEmpty, !uriString.hasPrefix("demo://") else {
            return nil
        }
        if let url = URL(string: uriString), url.isFileURL {
            return UIImage(contentsOfFile: url.path)
        }
        if FileManager.default.fileExists(atPath: uriString) {
            return UIImage(contentsOfFile: uriString)
        }
        return nil
    }

    private static func centerCropSquare(image: UIImage) -> UIImage {
        let side = min(image.size.width, image.size.height)
        let outputSide = min(maxSquareSidePx, max(minSquareSidePx, side))
        let targetSize = CGSize(width: outputSide, height: outputSide)
        let scale = outputSide / max(1, side)
        let drawWidth = image.size.width * scale
        let drawHeight = image.size.height * scale
        let origin = CGPoint(
            x: (outputSide - drawWidth) / 2.0,
            y: (outputSide - drawHeight) / 2.0
        )
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1.0
        let renderer = UIGraphicsImageRenderer(size: targetSize, format: format)
        return renderer.image { _ in
            image.draw(in: CGRect(origin: origin, size: CGSize(width: drawWidth, height: drawHeight)))
        }
    }

    private static func detectSensitiveRegions(
        cgImage: CGImage,
        width: CGFloat,
        height: CGFloat
    ) throws -> (faces: Int, plates: Int, regions: [CGRect]) {
        let faceRequest = VNDetectFaceRectanglesRequest()
        let plateRequest = VNDetectRectanglesRequest()
        plateRequest.minimumAspectRatio = 0.20
        plateRequest.maximumAspectRatio = 0.65
        plateRequest.minimumSize = 0.06
        plateRequest.maximumObservations = 6

        let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
        do {
            try handler.perform([faceRequest, plateRequest])
        } catch {
            throw IosPrivacyBlurError.visionDetectionFailed(error)
        }

        let imageBounds = CGRect(x: 0, y: 0, width: width, height: height)
        var regions: [CGRect] = []

        // Vision normalized coordinates have bottom-left origin, matching CoreImage coordinates.
        let faceBoxes = (faceRequest.results ?? []).map { obs -> CGRect in
            let rect = CGRect(
                x: obs.boundingBox.origin.x * width,
                y: obs.boundingBox.origin.y * height,
                width: obs.boundingBox.size.width * width,
                height: obs.boundingBox.size.height * height
            )
            return rect.insetBy(dx: -rect.width * 0.14, dy: -rect.height * 0.14).intersection(imageBounds)
        }.filter { !$0.isNull && $0.width > 4 && $0.height > 4 }
        regions.append(contentsOf: faceBoxes)

        // Filter rectangular plate candidates to the lower 62% of the photo (CI bottom-left y <= 0.62).
        let plateBoxes = (plateRequest.results ?? []).compactMap { obs -> CGRect? in
            let bb = obs.boundingBox
            guard bb.origin.y <= 0.62, bb.width >= 0.12, bb.height <= 0.30 else { return nil }
            let rect = CGRect(
                x: bb.origin.x * width,
                y: bb.origin.y * height,
                width: bb.size.width * width,
                height: bb.size.height * height
            )
            let expanded = rect.insetBy(dx: -rect.width * 0.10, dy: -rect.height * 0.10).intersection(imageBounds)
            return (!expanded.isNull && expanded.width > 4 && expanded.height > 4) ? expanded : nil
        }
        regions.append(contentsOf: plateBoxes)

        return (faces: faceBoxes.count, plates: plateBoxes.count, regions: regions)
    }

    private static func applyCoreImageBlur(to cgImage: CGImage, regions: [CGRect]) throws -> UIImage {
        let ciContext = CIContext(options: nil)
        let baseImage = CIImage(cgImage: cgImage)
        let extent = baseImage.extent
        var composited = baseImage

        for region in regions {
            let clipped = region.intersection(extent)
            guard !clipped.isNull, clipped.width > 2, clipped.height > 2 else { continue }
            let blockScale = max(12.0, min(28.0, min(clipped.width, clipped.height) / 5.0))

            guard let pixellate = CIFilter(name: "CIPixellate"),
                  let blur = CIFilter(name: "CIGaussianBlur") else {
                throw IosPrivacyBlurError.coreImageBlurFailed
            }
            pixellate.setValue(baseImage.cropped(to: clipped).clampedToExtent(), forKey: kCIInputImageKey)
            pixellate.setValue(blockScale, forKey: kCIInputScaleKey)
            guard let pixellated = pixellate.outputImage else {
                throw IosPrivacyBlurError.coreImageBlurFailed
            }
            blur.setValue(pixellated, forKey: kCIInputImageKey)
            blur.setValue(4.0, forKey: kCIInputRadiusKey)
            guard let blurred = blur.outputImage?.cropped(to: clipped) else {
                throw IosPrivacyBlurError.coreImageBlurFailed
            }

            composited = blurred.composited(over: composited)
        }

        guard let outCg = ciContext.createCGImage(composited, from: extent) else {
            throw IosPrivacyBlurError.coreImageBlurFailed
        }
        return UIImage(cgImage: outCg, scale: 1.0, orientation: .up)
    }
    #endif
}

// MARK: - Backend Endpoint Config, App Attestation & URLSession Transport

extension WordwayEndpointConfig {
    /// Reads backend URLs from `ProcessInfo.processInfo.environment` (scheme overrides) with
    /// fallback to `Bundle.main.infoDictionary` (populated from `project.yml` build settings).
    /// Blank or unresolved `$(...)` placeholders keep the app strictly offline-first.
    static func fromBundleAndEnvironment(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> WordwayEndpointConfig {
        let cloudUrl = resolveConfigValue(key: "WORDWAY_CLOUD_BASE_URL", bundle: bundle, environment: environment)
        let momentsUrl = resolveConfigValue(key: "WORDWAY_MOMENTS_BASE_URL", bundle: bundle, environment: environment)
        let modelPackUrl = resolveConfigValue(key: "WORDWAY_MODEL_PACK_BASE_URL", bundle: bundle, environment: environment)
        let appVersion =
            resolveConfigValue(key: "WORDWAY_APP_VERSION", bundle: bundle, environment: environment)
                ?? sanitizeConfigString(bundle.infoDictionary?["CFBundleShortVersionString"] as? String)
                ?? "1.0.0"

        return WordwayEndpointConfig.companion.fromRaw(
            cloudBaseUrl: cloudUrl,
            momentsBaseUrl: momentsUrl,
            appVersion: appVersion,
            attestationPlatform: CloudEngine.companion.ATTESTATION_PLATFORM_IOS,
            modelPackBaseUrl: modelPackUrl
        )
    }

    static func devAttestationSecret(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> String? {
        #if DEBUG
        return resolveConfigValue(key: "WORDWAY_ATTESTATION_SECRET_DEV", bundle: bundle, environment: environment)
        #else
        return nil
        #endif
    }

    static func googleIosClientId(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> String? {
        resolveConfigValue(key: "WORDWAY_GOOGLE_IOS_CLIENT_ID", bundle: bundle, environment: environment)
    }

    static func isMomentsFeatureEnabled(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> Bool {
        #if DEBUG
        if let raw = resolveConfigValue(key: "WORDWAY_ENABLE_MOMENTS", bundle: bundle, environment: environment) {
            return raw.lowercased() == "true" || raw == "1"
        }
        return true
        #else
        return IosMomentsReleaseGate.isReleaseMomentsAllowed(
            requestedFlag: resolveConfigValue(key: "WORDWAY_ENABLE_MOMENTS", bundle: bundle, environment: environment),
            momentsBaseUrl: resolveConfigValue(key: "WORDWAY_MOMENTS_BASE_URL", bundle: bundle, environment: environment),
            googleIosClientId: resolveConfigValue(key: "WORDWAY_GOOGLE_IOS_CLIENT_ID", bundle: bundle, environment: environment)
        )
        #endif
    }

    static func privacyPolicyUrl(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> String {
        resolveConfigValue(key: "WORDWAY_PRIVACY_POLICY_URL", bundle: bundle, environment: environment)
            ?? "https://wordway.app/privacy"
    }

    static func termsUrl(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> String {
        resolveConfigValue(key: "WORDWAY_TERMS_URL", bundle: bundle, environment: environment)
            ?? "https://wordway.app/terms"
    }

    private static func resolveConfigValue(
        key: String,
        bundle: Bundle,
        environment: [String: String]
    ) -> String? {
        if let envValue = sanitizeConfigString(environment[key]) {
            return envValue
        }
        if let plistValue = bundle.infoDictionary?[key] as? String {
            return sanitizeConfigString(plistValue)
        }
        return nil
    }

    private static func sanitizeConfigString(_ raw: String?) -> String? {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty else {
            return nil
        }
        // Ignore unexpanded Xcode build-setting placeholders such as "$(WORDWAY_CLOUD_BASE_URL)".
        if trimmed.hasPrefix("$(") && trimmed.hasSuffix(")") {
            return nil
        }
        return trimmed
    }
}

/// Anonymous installation-scoped `X-Device-Id` stored strictly on-device (never linked to
/// any Moments Account, per ADR-0003).
enum IosDeviceIdStore {
    private static let key = "wordway_anonymous_device_id"

    static func getOrCreateDeviceId(defaults: UserDefaults = .standard) -> String {
        if let existing = defaults.string(forKey: key)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !existing.isEmpty {
            return existing
        }
        let created = UUID().uuidString.lowercased()
        defaults.set(created, forKey: key)
        return created
    }
}

/// Production Apple DeviceCheck App Attest provider for iOS `/api/cloud/v1` requests (ADR-0003).
///
/// Resolution order:
/// 1. Optional custom `appAttestTokenFetcher` hook (tests or backend challenge-response).
/// 2. Physical iOS `DCAppAttestService.shared` (`isSupported`): generates & caches an attested
///    hardware `keyId` in `UserDefaults`, computes `SHA256` `clientDataHash` over
///    `deviceId + timestamp`, and signs a fresh `generateAssertion` per Cloud request.
/// 3. Non-production dev builds ONLY (`!isProductionBuild`): falls back to staging HMAC-SHA256
///    (`ww-attest.<hex>`) when `WORDWAY_ATTESTATION_SECRET_DEV` is explicitly provided.
/// 4. Fails closed (`nil`) otherwise so unattested binaries never reach Cloud GPU inference.
final class IosDeviceCheckAttestationProvider: NSObject, IosAttestationBridge {
    private static let keyIdStorageKey = "wordway_app_attest_key_id"
    private static let keyAttestedStorageKey = "wordway_app_attest_key_attested"

    let attestationPlatform: String = CloudEngine.companion.ATTESTATION_PLATFORM_IOS

    private let appAttestTokenFetcher: ((String) async -> String?)?
    private let devAttestationSecret: String?
    private let isProductionBuild: Bool
    private let defaults: UserDefaults

    static var defaultIsProductionBuild: Bool {
        #if DEBUG
        return false
        #else
        return true
        #endif
    }

    init(
        appAttestTokenFetcher: ((String) async -> String?)? = nil,
        devAttestationSecret: String? = nil,
        isProductionBuild: Bool = IosDeviceCheckAttestationProvider.defaultIsProductionBuild,
        defaults: UserDefaults = .standard
    ) {
        self.appAttestTokenFetcher = appAttestTokenFetcher
        self.devAttestationSecret = devAttestationSecret
        self.isProductionBuild = isProductionBuild
        self.defaults = defaults
        super.init()
    }

    var isAppAttestSupported: Bool {
        #if canImport(DeviceCheck) && os(iOS)
        return DCAppAttestService.shared.isSupported
        #else
        return false
        #endif
    }

    func attestationToken(deviceId: String, completion: @escaping (String?) -> Void) {
        let normalizedId = deviceId.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalizedId.isEmpty else {
            completion(nil)
            return
        }

        Task {
            if let fetcher = appAttestTokenFetcher,
               let platformToken = await fetcher(normalizedId)?.trimmingCharacters(in: .whitespacesAndNewlines),
               !platformToken.isEmpty {
                completion(platformToken)
                return
            }

            if let assertionToken = await generateDeviceCheckAssertionToken(deviceId: normalizedId) {
                completion(assertionToken)
                return
            }

            // Production builds MUST fail closed whenever Apple App Attest is unavailable (ADR-0003).
            guard !isProductionBuild else {
                completion(nil)
                return
            }

            if let secret = devAttestationSecret?.trimmingCharacters(in: .whitespacesAndNewlines),
               !secret.isEmpty,
               let signed = Self.signHmacAttestationToken(deviceId: normalizedId, secret: secret) {
                completion(signed)
                return
            }

            completion(nil)
        }
    }

    private func generateDeviceCheckAssertionToken(deviceId: String) async -> String? {
        #if canImport(DeviceCheck) && canImport(CryptoKit) && os(iOS)
        let service = DCAppAttestService.shared
        guard service.isSupported else {
            return nil
        }

        do {
            let keyId = try await getOrCreateAttestedKeyId(service: service, deviceId: deviceId)
            let timestampMs = Int64(Date().timeIntervalSince1970 * 1000)
            let clientDataPayload: [String: Any] = [
                "device_id": deviceId.lowercased(),
                "timestamp_ms": timestampMs
            ]
            guard let clientData = try? JSONSerialization.data(withJSONObject: clientDataPayload, options: [.sortedKeys]) else {
                return nil
            }
            let clientDataHash = Data(SHA256.hash(data: clientData))
            let assertionData = try await service.generateAssertion(keyId, clientDataHash: clientDataHash)

            let envelope: [String: Any] = [
                "key_id": keyId,
                "device_id": deviceId.lowercased(),
                "timestamp_ms": timestampMs,
                "client_data": Self.base64UrlEncode(clientData),
                "assertion": Self.base64UrlEncode(assertionData),
                "environment": isProductionBuild ? "production" : "development"
            ]
            guard let envelopeData = try? JSONSerialization.data(withJSONObject: envelope, options: [.sortedKeys]) else {
                return nil
            }
            return Self.base64UrlEncode(envelopeData)
        } catch {
            return nil
        }
        #else
        return nil
        #endif
    }

    #if canImport(DeviceCheck) && canImport(CryptoKit) && os(iOS)
    private func getOrCreateAttestedKeyId(
        service: DCAppAttestService,
        deviceId: String
    ) async throws -> String {
        let keyId: String
        if let cached = defaults.string(forKey: Self.keyIdStorageKey)?.trimmingCharacters(in: .whitespacesAndNewlines),
           !cached.isEmpty {
            keyId = cached
        } else {
            let generated = try await service.generateKey()
            defaults.set(generated, forKey: Self.keyIdStorageKey)
            defaults.set(false, forKey: Self.keyAttestedStorageKey)
            keyId = generated
        }

        if !defaults.bool(forKey: Self.keyAttestedStorageKey) {
            let timestampMs = Int64(Date().timeIntervalSince1970 * 1000)
            let attestInput = Data("\(deviceId.lowercased()):\(timestampMs)".utf8)
            let attestHash = Data(SHA256.hash(data: attestInput))
            _ = try await service.attestKey(keyId, clientDataHash: attestHash)
            defaults.set(true, forKey: Self.keyAttestedStorageKey)
        }

        return keyId
    }
    #endif

    static func signHmacAttestationToken(deviceId: String, secret: String) -> String? {
        #if canImport(CryptoKit)
        let key = SymmetricKey(data: Data(secret.utf8))
        let payload = Data(deviceId.trimmingCharacters(in: .whitespacesAndNewlines).lowercased().utf8)
        let mac = HMAC<SHA256>.authenticationCode(for: payload, using: key)
        let hex = mac.map { String(format: "%02x", $0) }.joined()
        return "ww-attest.\(hex)"
        #else
        return nil
        #endif
    }

    private static func base64UrlEncode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
}

/// Native iOS `URLSession` transport implementing both KMP network seams:
/// - `IosCloudHttpBridge` -> `CloudHttpTransport` (`/api/cloud/v1` multipart + SSE streaming)
/// - `IosMomentsHttpBridge` -> `MomentsRawHttpClient` (`/api/moments/v1` JSON API)
final class IosHttpTransport: NSObject, IosCloudHttpBridge, IosMomentsHttpBridge {
    private let cloudOrigin: String
    private let attestationPlatform: String
    private let session: URLSession
    private let streamLock = NSLock()
    private var activeAskStreams: [String: (token: UUID, task: Task<Void, Never>)] = [:]

    init(
        cloudBaseUrl: String = "",
        attestationPlatform: String = CloudEngine.companion.ATTESTATION_PLATFORM_IOS,
        session: URLSession = .shared
    ) {
        self.cloudOrigin = WordwayEndpointConfig.companion.normalizeCloudBaseUrl(raw: cloudBaseUrl)
            ?? cloudBaseUrl.trimmingCharacters(in: .whitespacesAndNewlines).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        self.attestationPlatform = attestationPlatform
        self.session = session
        super.init()
    }

    func cancelAskStream(askId: String) {
        streamLock.lock()
        let entry = activeAskStreams.removeValue(forKey: askId)
        streamLock.unlock()
        entry?.task.cancel()
    }

    func cancelAllAskStreams() {
        streamLock.lock()
        let tasks = activeAskStreams.values.map(\.task)
        activeAskStreams.removeAll()
        streamLock.unlock()
        for task in tasks {
            task.cancel()
        }
    }

    private func finishAskStream(askId: String, token: UUID) {
        streamLock.lock()
        if activeAskStreams[askId]?.token == token {
            activeAskStreams.removeValue(forKey: askId)
        }
        streamLock.unlock()
    }

    func streamAsk(
        request: CloudHttpRequest,
        onFrame: @escaping (CloudSseFrame) -> Void,
        onComplete: @escaping () -> Void
    ) {
        guard let urlRequest = buildCloudUrlRequest(request) else {
            onFrame(
                CloudSseFrameTransportError(
                    kind: CloudTransportErrorKind.networkUnavailable,
                    message: "Invalid Cloud API URL"
                )
            )
            onComplete()
            return
        }

        let askId = request.fields["ask_id"]?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
            ? (request.fields["ask_id"] ?? UUID().uuidString)
            : UUID().uuidString
        let streamToken = UUID()

        let streamTask = Task { [weak self] in
            defer {
                self?.finishAskStream(askId: askId, token: streamToken)
                onComplete()
            }
            guard let self else { return }
            do {
                try Task.checkCancellation()
                let (bytes, response) = try await self.session.bytes(for: urlRequest)
                guard let httpResp = response as? HTTPURLResponse else {
                    onFrame(
                        CloudSseFrameTransportError(
                            kind: CloudTransportErrorKind.networkUnavailable,
                            message: "Non-HTTP Cloud response"
                        )
                    )
                    return
                }

                let statusCode = Int32(httpResp.statusCode)
                if !(200...299).contains(httpResp.statusCode) {
                    var errorBytes = Data()
                    for try await byte in bytes {
                        try Task.checkCancellation()
                        errorBytes.append(byte)
                    }
                    let errorText = String(data: errorBytes, encoding: .utf8) ?? ""
                    onFrame(CloudSseFrameHttpError(statusCode: statusCode, body: errorText))
                    return
                }

                var currentEvent: String?
                var dataLines: [String] = []

                func flushEvent() {
                    if let ev = currentEvent, !ev.isEmpty, !dataLines.isEmpty {
                        onFrame(CloudSseFrameEvent(event: ev, data: dataLines.joined(separator: "\n")))
                    }
                    currentEvent = nil
                    dataLines.removeAll(keepingCapacity: true)
                }

                for try await rawLine in bytes.lines {
                    try Task.checkCancellation()
                    let line = rawLine.trimmingCharacters(in: CharacterSet(charactersIn: "\r"))
                    if line.isEmpty {
                        flushEvent()
                    } else if line.hasPrefix("event:") {
                        currentEvent = String(line.dropFirst("event:".count)).trimmingCharacters(in: .whitespaces)
                    } else if line.hasPrefix("data:") {
                        dataLines.append(String(line.dropFirst("data:".count)).trimmingCharacters(in: .whitespaces))
                    }
                }
                flushEvent()
            } catch let urlError as URLError where urlError.code == .cancelled {
                onFrame(
                    CloudSseFrameTransportError(
                        kind: CloudTransportErrorKind.cancelled,
                        message: "Cloud request cancelled"
                    )
                )
            } catch let urlError as URLError where urlError.code == .timedOut {
                onFrame(
                    CloudSseFrameTransportError(
                        kind: CloudTransportErrorKind.timeout,
                        message: urlError.localizedDescription
                    )
                )
            } catch is CancellationError {
                onFrame(
                    CloudSseFrameTransportError(
                        kind: CloudTransportErrorKind.cancelled,
                        message: "Cloud request cancelled"
                    )
                )
            } catch {
                onFrame(
                    CloudSseFrameTransportError(
                        kind: CloudTransportErrorKind.networkUnavailable,
                        message: error.localizedDescription
                    )
                )
            }
        }

        streamLock.lock()
        let previous = activeAskStreams.updateValue((token: streamToken, task: streamTask), forKey: askId)
        streamLock.unlock()
        previous?.task.cancel()
    }

    func cancelAsk(
        request: CloudHttpRequest,
        completion: @escaping (CloudHttpResponse) -> Void
    ) {
        guard let urlRequest = buildCloudUrlRequest(request) else {
            completion(CloudHttpResponse(statusCode: 0, body: "{\"code\":\"BAD_REQUEST\",\"message\":\"Invalid URL\"}"))
            return
        }
        Task {
            do {
                let (data, response) = try await session.data(for: urlRequest)
                let status = Int32((response as? HTTPURLResponse)?.statusCode ?? 0)
                let body = String(data: data, encoding: .utf8) ?? ""
                completion(CloudHttpResponse(statusCode: status, body: body))
            } catch {
                completion(CloudHttpResponse(statusCode: 0, body: "{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"Network error\"}"))
            }
        }
    }

    func assessPronunciation(
        request: CloudHttpRequest,
        completion: @escaping (CloudHttpResponse) -> Void
    ) {
        guard let urlRequest = buildCloudUrlRequest(request) else {
            completion(CloudHttpResponse(statusCode: 503, body: "{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"Invalid URL\"}"))
            return
        }
        Task {
            do {
                let (data, response) = try await session.data(for: urlRequest)
                let status = Int32((response as? HTTPURLResponse)?.statusCode ?? 503)
                let body = String(data: data, encoding: .utf8) ?? ""
                completion(CloudHttpResponse(statusCode: status, body: body))
            } catch {
                completion(CloudHttpResponse(statusCode: 503, body: "{\"code\":\"SERVICE_UNAVAILABLE\",\"message\":\"Network error\"}"))
            }
        }
    }

    func execute(
        request: MomentsRawHttpRequest,
        completion: @escaping (MomentsRawHttpResponse) -> Void
    ) {
        guard let url = URL(string: request.url) else {
            completion(MomentsRawHttpResponseNetworkError(message: "Invalid Moments URL"))
            return
        }
        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = request.method.uppercased()
        urlRequest.timeoutInterval = 30
        for (key, value) in request.headers {
            urlRequest.setValue(value, forHTTPHeaderField: key)
        }
        if let binaryBody = request.binaryBody {
            urlRequest.httpBody = Self.dataFromKotlinByteArray(binaryBody)
        } else if let jsonBody = request.jsonBody {
            urlRequest.httpBody = Data(jsonBody.utf8)
            if urlRequest.value(forHTTPHeaderField: "Content-Type") == nil {
                urlRequest.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            }
        }

        Task {
            do {
                let (data, response) = try await session.data(for: urlRequest)
                guard let httpResp = response as? HTTPURLResponse else {
                    completion(MomentsRawHttpResponseNetworkError(message: "Non-HTTP Moments response"))
                    return
                }
                let body = httpResp.statusCode == 204 ? "" : (String(data: data, encoding: .utf8) ?? "")
                completion(
                    MomentsRawHttpResponseHttp(
                        statusCode: Int32(httpResp.statusCode),
                        body: body,
                        headers: Self.responseHeaders(from: httpResp)
                    )
                )
            } catch {
                completion(MomentsRawHttpResponseNetworkError(message: error.localizedDescription))
            }
        }
    }

    func uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: KotlinByteArray,
        headers: [String: String],
        completion: @escaping (MomentsRawHttpResponse) -> Void
    ) {
        guard let url = URL(string: uploadUrl) else {
            completion(MomentsRawHttpResponseNetworkError(message: "Invalid presigned upload URL"))
            return
        }
        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "PUT"
        urlRequest.timeoutInterval = 30
        for (key, value) in headers {
            if key.caseInsensitiveCompare("Content-Type") != .orderedSame &&
                key.caseInsensitiveCompare("Authorization") != .orderedSame
            {
                urlRequest.setValue(value, forHTTPHeaderField: key)
            }
        }
        urlRequest.setValue(contentType, forHTTPHeaderField: "Content-Type")
        let bodyData = Self.dataFromKotlinByteArray(bytes)

        Task {
            do {
                let (data, response) = try await session.upload(for: urlRequest, from: bodyData)
                guard let httpResp = response as? HTTPURLResponse else {
                    completion(MomentsRawHttpResponseNetworkError(message: "Non-HTTP presigned upload response"))
                    return
                }
                let body = httpResp.statusCode == 204 ? "" : (String(data: data, encoding: .utf8) ?? "")
                completion(
                    MomentsRawHttpResponseHttp(
                        statusCode: Int32(httpResp.statusCode),
                        body: body,
                        headers: Self.responseHeaders(from: httpResp)
                    )
                )
            } catch {
                completion(MomentsRawHttpResponseNetworkError(message: error.localizedDescription))
            }
        }
    }

    private static func responseHeaders(from response: HTTPURLResponse) -> [String: String] {
        var headers: [String: String] = [:]
        for (key, value) in response.allHeaderFields {
            if let name = key as? String {
                headers[name] = String(describing: value)
            }
        }
        return headers
    }

    private static func dataFromKotlinByteArray(_ bytes: KotlinByteArray) -> Data {
        let count = Int(bytes.size)
        guard count > 0 else { return Data() }
        var data = Data(count: count)
        for index in 0..<count {
            data[index] = UInt8(bitPattern: bytes.get(index: Int32(index)))
        }
        return data
    }

    private func buildCloudUrlRequest(_ request: CloudHttpRequest) -> URLRequest? {
        let normalizedPath = request.path.hasPrefix("/") ? request.path : "/\(request.path)"
        guard let url = URL(string: "\(cloudOrigin)\(normalizedPath)") else {
            return nil
        }

        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = request.method.uppercased()
        urlRequest.timeoutInterval = 45
        var hasAttestationPlatformHeader = false
        for (key, value) in request.headers {
            urlRequest.setValue(value, forHTTPHeaderField: key)
            if key.caseInsensitiveCompare(CloudEngine.companion.HEADER_ATTESTATION_PLATFORM) == .orderedSame {
                hasAttestationPlatformHeader = true
            }
        }
        if !hasAttestationPlatformHeader && !attestationPlatform.isEmpty {
            urlRequest.setValue(
                attestationPlatform,
                forHTTPHeaderField: CloudEngine.companion.HEADER_ATTESTATION_PLATFORM
            )
        }

        if let jsonBody = request.jsonBody {
            urlRequest.httpBody = Data(jsonBody.utf8)
            if urlRequest.value(forHTTPHeaderField: "Content-Type") == nil {
                urlRequest.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            }
        } else if request.method.uppercased() == "POST" {
            let boundary = "----WordwayBoundary\(UUID().uuidString.replacingOccurrences(of: "-", with: ""))"
            urlRequest.setValue("multipart/form-data; boundary=\(boundary)", forHTTPHeaderField: "Content-Type")
            urlRequest.httpBody = buildMultipartData(boundary: boundary, request: request)
        }
        return urlRequest
    }

    private func buildMultipartData(boundary: String, request: CloudHttpRequest) -> Data {
        var body = Data()
        func appendUtf8(_ string: String) {
            body.append(Data(string.utf8))
        }

        for (name, value) in request.fields {
            appendUtf8("--\(boundary)\r\n")
            appendUtf8("Content-Disposition: form-data; name=\"\(name)\"\r\n")
            appendUtf8("Content-Type: text/plain; charset=utf-8\r\n\r\n")
            appendUtf8(value)
            appendUtf8("\r\n")
        }

        if let photoUri = request.photoUri, let data = Self.readLocalFileData(uriString: photoUri), !data.isEmpty {
            let lower = photoUri.lowercased()
            let (fileName, mimeType) = lower.hasSuffix(".webp")
                ? ("photo.webp", "image/webp")
                : (lower.hasSuffix(".png") ? ("photo.png", "image/png") : ("photo.jpg", "image/jpeg"))
            appendUtf8("--\(boundary)\r\n")
            appendUtf8("Content-Disposition: form-data; name=\"photo\"; filename=\"\(fileName)\"\r\n")
            appendUtf8("Content-Type: \(mimeType)\r\n\r\n")
            body.append(data)
            appendUtf8("\r\n")
        }

        if let audioUri = request.audioUri, let data = Self.readLocalFileData(uriString: audioUri), !data.isEmpty {
            let lower = audioUri.lowercased()
            let (fileName, mimeType) = (lower.hasSuffix(".m4a") || lower.hasSuffix(".mp4"))
                ? ("audio.m4a", "audio/mp4")
                : ("audio.wav", "audio/wav")
            appendUtf8("--\(boundary)\r\n")
            appendUtf8("Content-Disposition: form-data; name=\"audio\"; filename=\"\(fileName)\"\r\n")
            appendUtf8("Content-Type: \(mimeType)\r\n\r\n")
            body.append(data)
            appendUtf8("\r\n")
        }

        appendUtf8("--\(boundary)--\r\n")
        return body
    }

    static func readLocalUriKotlinByteArray(uriString: String) -> KotlinByteArray? {
        guard let data = readLocalFileData(uriString: uriString), !data.isEmpty else { return nil }
        let out = KotlinByteArray(size: Int32(data.count))
        for (idx, byte) in data.enumerated() {
            out.set(index: Int32(idx), value: Int8(bitPattern: byte))
        }
        return out
    }

    private static func readLocalFileData(uriString: String) -> Data? {
        let trimmed = uriString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.hasPrefix("demo://") else { return nil }
        if let url = URL(string: trimmed), url.isFileURL {
            return try? Data(contentsOf: url)
        }
        if FileManager.default.fileExists(atPath: trimmed) {
            return try? Data(contentsOf: URL(fileURLWithPath: trimmed))
        }
        return nil
    }
}

// MARK: - Resumable HTTP Range ModelPack Downloader & Real Wi-Fi Detection

/// Real iOS Wi-Fi / wired Ethernet reachability monitor built on `Network.NWPathMonitor`.
final class IosConnectivityChecker {
    private let lock = NSLock()
    private var wifiAvailable: Bool = false
    #if canImport(Network)
    private let monitor = NWPathMonitor()
    private let monitorQueue = DispatchQueue(label: "com.wordway.ios.connectivity.monitor")
    #endif

    init() {
        #if canImport(Network)
        monitor.pathUpdateHandler = { [weak self] path in
            let onWifi = path.status == .satisfied &&
                (path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet))
            self?.setWifiAvailable(onWifi)
        }
        monitor.start(queue: monitorQueue)
        #else
        setWifiAvailable(true)
        #endif
    }

    deinit {
        #if canImport(Network)
        monitor.cancel()
        #endif
    }

    var isOnWifi: Bool {
        lock.lock()
        defer { lock.unlock() }
        return wifiAvailable
    }

    private func setWifiAvailable(_ value: Bool) {
        lock.lock()
        wifiAvailable = value
        lock.unlock()
    }
}

private final class SingleHopSessionDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    private let cancellation: TransferCancellationToken
    private let onHeaders: (SingleHopHeaders) -> KotlinBoolean
    private let onChunk: (KotlinByteArray, KotlinInt) -> KotlinBoolean
    private let onComplete: (SingleHopOutcome) -> Void

    private let lock = NSLock()
    private var receivedHeaders: SingleHopHeaders?
    private var rejectedBodyHeaders: SingleHopHeaders?
    private var explicitTransportError: String?
    private var bytesStreamed: Int64 = 0
    private var externallyCancelled: Bool = false
    private var completed: Bool = false
    private var unregisterCancelHook: (() -> Void)?

    init(
        cancellation: TransferCancellationToken,
        onHeaders: @escaping (SingleHopHeaders) -> KotlinBoolean,
        onChunk: @escaping (KotlinByteArray, KotlinInt) -> KotlinBoolean,
        onComplete: @escaping (SingleHopOutcome) -> Void
    ) {
        self.cancellation = cancellation
        self.onHeaders = onHeaders
        self.onChunk = onChunk
        self.onComplete = onComplete
        super.init()
    }

    func attachUnregister(_ hook: @escaping () -> Void) {
        lock.lock()
        if completed {
            lock.unlock()
            hook()
            return
        }
        unregisterCancelHook = hook
        lock.unlock()
    }

    func markExternallyCancelled() {
        lock.lock()
        externallyCancelled = true
        lock.unlock()
    }

    func completeOnce(_ outcome: SingleHopOutcome) {
        lock.lock()
        if completed {
            lock.unlock()
            return
        }
        completed = true
        let unregister = unregisterCancelHook
        unregisterCancelHook = nil
        lock.unlock()
        unregister?()
        onComplete(outcome)
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        // KMP ModelPacksModule owns 100% of redirect policy (scheme check, 8-hop cap,
        // RFC 3986 relative Location resolution, and Range header preservation).
        completionHandler(nil)
    }

    func urlSession(
        _ session: URLSession,
        dataTask: URLSessionDataTask,
        didReceive response: URLResponse,
        completionHandler: @escaping (URLSession.ResponseDisposition) -> Void
    ) {
        if isCancelled() {
            completionHandler(.cancel)
            return
        }
        guard let http = response as? HTTPURLResponse else {
            lock.lock()
            explicitTransportError = "Phản hồi HTTP không hợp lệ"
            lock.unlock()
            completionHandler(.cancel)
            return
        }

        let parsedContentLength: KotlinLong? = {
            if let raw = http.value(forHTTPHeaderField: "Content-Length")?
                .trimmingCharacters(in: .whitespacesAndNewlines),
               let val = Int64(raw), val >= 0 {
                return KotlinLong(value: val)
            }
            if http.expectedContentLength >= 0 {
                return KotlinLong(value: http.expectedContentLength)
            }
            return nil
        }()
        let headers = SingleHopHeaders(
            statusCode: Int32(http.statusCode),
            location: http.value(forHTTPHeaderField: "Location"),
            contentRange: http.value(forHTTPHeaderField: "Content-Range"),
            contentLength: parsedContentLength
        )
        lock.lock()
        receivedHeaders = headers
        lock.unlock()

        if !onHeaders(headers).boolValue {
            lock.lock()
            rejectedBodyHeaders = headers
            lock.unlock()
            completionHandler(.cancel)
            return
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard !data.isEmpty else { return }
        if isCancelled() {
            dataTask.cancel()
            return
        }
        let kotlinBytes = Self.kotlinByteArray(from: data)
        if !onChunk(kotlinBytes, KotlinInt(value: Int32(data.count))).boolValue {
            lock.lock()
            explicitTransportError = "Lỗi ghi tệp gói mô hình xuống bộ nhớ thiết bị"
            lock.unlock()
            dataTask.cancel()
            return
        }
        lock.lock()
        bytesStreamed += Int64(data.count)
        lock.unlock()
        if isCancelled() {
            dataTask.cancel()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.lock()
        let wasCancelled = externallyCancelled || cancellation.isCancelled
        let rejectedHeaders = rejectedBodyHeaders
        let explicitError = explicitTransportError
        let headers = receivedHeaders
        let streamed = bytesStreamed
        lock.unlock()

        let outcome: SingleHopOutcome
        if wasCancelled {
            outcome = SingleHopOutcomeCancelled.shared
        } else if let rejectedHeaders {
            outcome = SingleHopOutcomeCompleted(headers: rejectedHeaders, bytesStreamed: 0)
        } else if let explicitError {
            outcome = SingleHopOutcomeTransportError(message: explicitError)
        } else if let error {
            if (error as? URLError)?.code == .cancelled {
                outcome = SingleHopOutcomeCancelled.shared
            } else {
                outcome = SingleHopOutcomeTransportError(message: error.localizedDescription)
            }
        } else if let headers {
            outcome = SingleHopOutcomeCompleted(headers: headers, bytesStreamed: streamed)
        } else {
            outcome = SingleHopOutcomeTransportError(message: "Phản hồi HTTP không hợp lệ")
        }

        completeOnce(outcome)
        session.finishTasksAndInvalidate()
    }

    private func isCancelled() -> Bool {
        lock.lock()
        let local = externallyCancelled
        lock.unlock()
        return local || cancellation.isCancelled
    }

    private static func kotlinByteArray(from data: Data) -> KotlinByteArray {
        let count = data.count
        let kotlinBytes = KotlinByteArray(size: Int32(count))
        data.withUnsafeBytes { rawBuffer in
            let typed = rawBuffer.bindMemory(to: Int8.self)
            for idx in 0..<count {
                kotlinBytes.set(index: Int32(idx), value: typed[idx])
            }
        }
        return kotlinBytes
    }
}

/// Thin OS single-hop HTTP adapter behind KMP `ModelPackTransferPort` (ADR-0008).
final class IosModelPackTransferAdapter: NSObject, IosModelPackTransferBridge {
    private let connectivityChecker: IosConnectivityChecker

    init(connectivityChecker: IosConnectivityChecker = IosConnectivityChecker()) {
        self.connectivityChecker = connectivityChecker
        super.init()
    }

    func isOnWifi() -> Bool {
        connectivityChecker.isOnWifi
    }

    func executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: @escaping (SingleHopHeaders) -> KotlinBoolean,
        onChunk: @escaping (KotlinByteArray, KotlinInt) -> KotlinBoolean,
        onComplete: @escaping (SingleHopOutcome) -> Void
    ) {
        if cancellation.isCancelled {
            onComplete(SingleHopOutcomeCancelled.shared)
            return
        }
        guard let url = URL(string: request.url) else {
            onComplete(SingleHopOutcomeTransportError(message: "URL tải xuống không hợp lệ"))
            return
        }

        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "GET"
        urlRequest.cachePolicy = .reloadIgnoringLocalCacheData
        let timeoutSeconds = max(1.0, TimeInterval(max(request.connectTimeoutMs, request.readTimeoutMs)) / 1000.0)
        urlRequest.timeoutInterval = timeoutSeconds
        for (key, value) in request.headers {
            urlRequest.setValue(value, forHTTPHeaderField: key)
        }
        if let rangeHeader = request.rangeHeader, !rangeHeader.isEmpty {
            urlRequest.setValue(rangeHeader, forHTTPHeaderField: "Range")
        }

        let config = URLSessionConfiguration.ephemeral
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        config.timeoutIntervalForRequest = timeoutSeconds
        config.timeoutIntervalForResource = 60 * 60

        let delegate = SingleHopSessionDelegate(
            cancellation: cancellation,
            onHeaders: onHeaders,
            onChunk: onChunk,
            onComplete: onComplete
        )
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        let task = session.dataTask(with: urlRequest)

        let unregister = cancellation.onCancel {
            delegate.markExternallyCancelled()
            task.cancel()
        }
        delegate.attachUnregister(unregister)

        if cancellation.isCancelled {
            delegate.markExternallyCancelled()
            task.cancel()
            session.invalidateAndCancel()
            delegate.completeOnce(SingleHopOutcomeCancelled.shared)
            return
        }

        task.resume()
    }
}

private final class IosPartFileWriter: NSObject, IosPartFileWriterBridge {
    private let lock = NSLock()
    private var handle: FileHandle?

    init(fileUrl: URL, startOffset: Int64) throws {
        super.init()
        let dir = fileUrl.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try IosMediaStorage.excludeFromBackup(dir)
        if !FileManager.default.fileExists(atPath: fileUrl.path) {
            guard FileManager.default.createFile(atPath: fileUrl.path, contents: nil) else {
                throw NSError(
                    domain: "com.wordway.modelpack.storage",
                    code: 1,
                    userInfo: [NSLocalizedDescriptionKey: "Unable to create part file at \(fileUrl.lastPathComponent)"]
                )
            }
        }
        try IosMediaStorage.excludeFromBackup(fileUrl)

        let opened = try FileHandle(forWritingTo: fileUrl)
        do {
            let offset = UInt64(max(0, startOffset))
            try opened.truncate(atOffset: offset)
            try opened.seek(toOffset: offset)
        } catch {
            try? opened.close()
            throw error
        }
        self.handle = opened
    }

    func write(bytes: KotlinByteArray, offset: Int32, length: Int32) -> String? {
        guard length > 0 else { return nil }
        let start = max(0, Int(offset))
        let available = max(0, Int(bytes.size) - start)
        let count = min(Int(length), available)
        guard count > 0 else { return nil }

        var data = Data(count: count)
        data.withUnsafeMutableBytes { rawBuffer in
            let typed = rawBuffer.bindMemory(to: Int8.self)
            for idx in 0..<count {
                typed[idx] = bytes.get(index: Int32(start + idx))
            }
        }
        lock.lock()
        let activeHandle = handle
        lock.unlock()
        guard let activeHandle else {
            return "Part file handle is closed"
        }
        do {
            try activeHandle.write(contentsOf: data)
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func sync() -> String? {
        lock.lock()
        let activeHandle = handle
        lock.unlock()
        guard let activeHandle else {
            return nil
        }
        do {
            try activeHandle.synchronize()
            return nil
        } catch {
            return error.localizedDescription
        }
    }

    func close() -> String? {
        lock.lock()
        let activeHandle = handle
        handle = nil
        lock.unlock()
        guard let activeHandle else {
            return nil
        }
        do {
            try activeHandle.close()
            return nil
        } catch {
            return error.localizedDescription
        }
    }
}

/// Thin OS filesystem & CryptoKit SHA-256 adapter behind KMP `IosModelPackStorageBridge` (ADR-0008, ADR-0010, ADR-0011).
/// Marks `Application Support/model_packs`, `.part`/`.litertlm` files, extracted ZIP directories, and
/// direct multi-file staging/installed directories with `isExcludedFromBackup = true` (Apple Guideline 2.23)
/// and propagates every disk I/O error to KMP.
final class IosModelPackStorageAdapter: NSObject, IosModelPackStorageBridge {
    private let storageDir: URL
    private static let hashBufferBytes = 64 * 1024
    private static let multiFileStagingSuffix = ".staging"

    init(storageDir: URL? = nil) {
        if let customDir = storageDir {
            self.storageDir = customDir
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.storageDir = appSupport.appendingPathComponent("model_packs", isDirectory: true)
        }
        super.init()
        try? ensureStorageDirExcluded()
    }

    func freeStorageBytes() -> Int64 {
        let homeUrl = URL(fileURLWithPath: NSHomeDirectory())
        let values = try? homeUrl.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey])
        if let bytes = values?.volumeAvailableCapacityForImportantUsage, bytes > 0 {
            return bytes
        }
        return 0
    }

    func scanFiles(descriptors: [ModelPackDescriptor]) -> ModelPackDiskScan {
        try? ensureStorageDirExcluded()
        var installedIds = Set<String>()
        var partialBytes: [String: KotlinLong] = [:]
        for descriptor in descriptors {
            let installedPath: String? =
                descriptor.isDirectoryPack
                ? installedDirectoryPath(descriptor: descriptor)
                : installedFilePath(descriptor: descriptor)
            if installedPath != nil {
                installedIds.insert(descriptor.id)
            } else {
                let size = partFileSize(descriptor: descriptor)
                if size > 0 {
                    partialBytes[descriptor.id] = KotlinLong(value: size)
                }
            }
        }
        return ModelPackDiskScan(
            installedPackIds: installedIds,
            partialBytesByPackId: partialBytes
        )
    }

    func partFileSize(descriptor: ModelPackDescriptor) -> Int64 {
        if descriptor.archiveFormat == .multiFileManifest {
            let stagingRoot = multiFileStagingDirUrl(descriptor: descriptor)
            guard isDirectory(at: stagingRoot) else { return 0 }
            if !descriptor.remoteFiles.isEmpty {
                var total: Int64 = 0
                for remoteFile in descriptor.remoteFiles {
                    total += stagedFileSize(descriptor: descriptor, relativePath: remoteFile.relativePath)
                }
                return total
            }
            return recursiveDirectoryFileBytes(at: stagingRoot)
        }
        let partUrl = partFileUrl(descriptor: descriptor)
        guard isRegularFile(at: partUrl) else { return 0 }
        return fileSizeBytes(at: partUrl)
    }

    func installedFilePath(descriptor: ModelPackDescriptor) -> String? {
        if descriptor.isDirectoryPack {
            return installedDirectoryPath(descriptor: descriptor)
        }
        let target = installedFileUrl(descriptor: descriptor)
        guard isRegularFile(at: target), fileSizeBytes(at: target) > 0 else {
            return nil
        }
        return target.path
    }

    func installedDirectoryPath(descriptor: ModelPackDescriptor) -> String? {
        guard descriptor.isDirectoryPack else {
            return nil
        }
        let target = installedFileUrl(descriptor: descriptor)
        guard let verifiedPath = IosZipArchiveExtractor.verifiedDirectoryPath(
            at: target,
            expectedSha256: descriptor.checksumSha256
        ) else {
            return nil
        }
        if descriptor.archiveFormat == .multiFileManifest {
            let manifestUrl = target.appendingPathComponent(
                IosOnnxSpeechPackManifest.manifestFileName,
                isDirectory: false
            )
            guard isRegularFile(at: manifestUrl) else {
                return nil
            }
            for remoteFile in descriptor.remoteFiles {
                guard let fileUrl = resolveSafeStagedFileUrl(
                    root: target,
                    relativePath: remoteFile.relativePath,
                    checkSymlinks: true
                ),
                isRegularFile(at: fileUrl) else {
                    return nil
                }
            }
        }
        return verifiedPath
    }

    func openPartWriter(descriptor: ModelPackDescriptor, startOffset: Int64) -> IosPartFileOpenResult {
        do {
            try ensureStorageDirExcluded()
            let writer = try IosPartFileWriter(
                fileUrl: partFileUrl(descriptor: descriptor),
                startOffset: startOffset
            )
            return IosPartFileOpenResult(writer: writer, errorMessage: nil)
        } catch {
            return IosPartFileOpenResult(writer: nil, errorMessage: error.localizedDescription)
        }
    }

    func computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Bool,
        cancellation: TransferCancellationToken
    ) -> String? {
        if cancellation.isCancelled {
            return nil
        }
        if !fromPartFile && descriptor.isDirectoryPack {
            return IosZipArchiveExtractor.readVerifiedMarkerSha256(
                at: installedFileUrl(descriptor: descriptor)
            )
        }
        let targetUrl = fromPartFile
            ? partFileUrl(descriptor: descriptor)
            : installedFileUrl(descriptor: descriptor)
        guard isRegularFile(at: targetUrl) else {
            return nil
        }
        return computeFileSha256Hex(at: targetUrl, cancellation: cancellation)
    }

    func atomicCommitPart(descriptor: ModelPackDescriptor) -> IosAtomicCommitResult {
        do {
            try ensureStorageDirExcluded()
            let partUrl = partFileUrl(descriptor: descriptor)
            let finalUrl = installedFileUrl(descriptor: descriptor)
            if descriptor.archiveFormat == .zipArchive {
                guard isRegularFile(at: partUrl),
                      let partSha256 = computeFileSha256Hex(at: partUrl, cancellation: nil),
                      !partSha256.isEmpty else {
                    return IosAtomicCommitResult(
                        installedPath: nil,
                        errorMessage: "Không thể xác minh tệp nén gói mô hình trước khi giải nén."
                    )
                }
                let extractedPath = try IosZipArchiveExtractor.extractArchiveAtomically(
                    archiveUrl: partUrl,
                    destinationDir: finalUrl,
                    verifiedSha256: partSha256,
                    maxExtractedBytes: IosZipArchiveExtractor.maxUncompressedBytes(
                        declaredExtractedBytes: descriptor.extractedSizeBytes?.int64Value,
                        archiveSizeBytes: descriptor.sizeBytes
                    )
                )
                try? FileManager.default.removeItem(at: partUrl)
                return IosAtomicCommitResult(installedPath: extractedPath, errorMessage: nil)
            }
            if FileManager.default.fileExists(atPath: finalUrl.path) {
                _ = try FileManager.default.replaceItemAt(
                    finalUrl,
                    withItemAt: partUrl,
                    backupItemName: nil,
                    options: [.usingNewMetadataOnly]
                )
            } else {
                try FileManager.default.moveItem(at: partUrl, to: finalUrl)
            }
            try IosMediaStorage.excludeFromBackup(finalUrl)
            return IosAtomicCommitResult(installedPath: finalUrl.path, errorMessage: nil)
        } catch {
            return IosAtomicCommitResult(installedPath: nil, errorMessage: error.localizedDescription)
        }
    }

    func stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String
    ) -> Int64 {
        let stagingRoot = multiFileStagingDirUrl(descriptor: descriptor)
        guard isDirectory(at: stagingRoot),
              let targetUrl = resolveSafeStagedFileUrl(
                  root: stagingRoot,
                  relativePath: relativePath,
                  checkSymlinks: true
              ),
              isRegularFile(at: targetUrl) else {
            return 0
        }
        return fileSizeBytes(at: targetUrl)
    }

    func openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Int64
    ) -> IosPartFileOpenResult {
        do {
            try ensureStorageDirExcluded()
            let stagingRoot = multiFileStagingDirUrl(descriptor: descriptor)
            try FileManager.default.createDirectory(at: stagingRoot, withIntermediateDirectories: true)
            try IosMediaStorage.excludeFromBackup(stagingRoot)

            guard let targetUrl = resolveSafeStagedFileUrl(
                root: stagingRoot,
                relativePath: relativePath,
                checkSymlinks: true
            ) else {
                return IosPartFileOpenResult(
                    writer: nil,
                    errorMessage: "Đường dẫn tệp tạm không hợp lệ: \(relativePath)"
                )
            }

            let parentDir = targetUrl.deletingLastPathComponent()
            try FileManager.default.createDirectory(at: parentDir, withIntermediateDirectories: true)
            guard isWithinCanonicalRoot(target: parentDir, root: stagingRoot) else {
                return IosPartFileOpenResult(
                    writer: nil,
                    errorMessage: "Thư mục đích vượt khỏi phạm vi lưu trữ an toàn: \(relativePath)"
                )
            }
            try IosMediaStorage.excludeFromBackup(parentDir)

            guard !isSymbolicLink(at: targetUrl) else {
                return IosPartFileOpenResult(
                    writer: nil,
                    errorMessage: "Từ chối ghi vào liên kết tượng trưng: \(relativePath)"
                )
            }

            let writer = try IosPartFileWriter(
                fileUrl: targetUrl,
                startOffset: startOffset
            )
            return IosPartFileOpenResult(writer: writer, errorMessage: nil)
        } catch {
            return IosPartFileOpenResult(writer: nil, errorMessage: error.localizedDescription)
        }
    }

    func computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken
    ) -> String? {
        if cancellation.isCancelled {
            return nil
        }
        let stagingRoot = multiFileStagingDirUrl(descriptor: descriptor)
        guard isDirectory(at: stagingRoot),
              let targetUrl = resolveSafeStagedFileUrl(
                  root: stagingRoot,
                  relativePath: relativePath,
                  checkSymlinks: true
              ),
              isRegularFile(at: targetUrl) else {
            return nil
        }
        return computeFileSha256Hex(at: targetUrl, cancellation: cancellation)
    }

    func atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String
    ) -> IosAtomicCommitResult {
        let normalizedSha256 = verifiedBundleSha256
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .lowercased()
        guard !normalizedSha256.isEmpty else {
            return IosAtomicCommitResult(
                installedPath: nil,
                errorMessage: "Thiếu mã SHA-256 hợp lệ để hoàn tất thư mục gói mô hình."
            )
        }

        let stagingRoot = multiFileStagingDirUrl(descriptor: descriptor)
        let finalUrl = installedFileUrl(descriptor: descriptor)
        let fm = FileManager.default
        let backupUrl = storageDir.appendingPathComponent(
            "\(descriptor.localFileName).commit-backup",
            isDirectory: true
        )
        var movedFinalToBackup = false

        do {
            try ensureStorageDirExcluded()
            guard isDirectory(at: stagingRoot) else {
                return IosAtomicCommitResult(
                    installedPath: nil,
                    errorMessage: "Không tìm thấy thư mục tạm của gói mô hình."
                )
            }

            for remoteFile in descriptor.remoteFiles {
                guard let stagedUrl = resolveSafeStagedFileUrl(
                    root: stagingRoot,
                    relativePath: remoteFile.relativePath,
                    checkSymlinks: true
                ),
                isRegularFile(at: stagedUrl) else {
                    return IosAtomicCommitResult(
                        installedPath: nil,
                        errorMessage: "Thiếu tệp đã xác minh trong thư mục tạm: \(remoteFile.relativePath)"
                    )
                }
            }

            let trimmedManifest = manifestJson.trimmingCharacters(in: .whitespacesAndNewlines)
            if !trimmedManifest.isEmpty {
                let manifestUrl = stagingRoot.appendingPathComponent(
                    IosOnnxSpeechPackManifest.manifestFileName,
                    isDirectory: false
                )
                guard let manifestData = trimmedManifest.data(using: .utf8) else {
                    return IosAtomicCommitResult(
                        installedPath: nil,
                        errorMessage: "Không thể mã hóa tệp manifest.json."
                    )
                }
                try manifestData.write(to: manifestUrl, options: [.atomic])
            }

            let markerUrl = stagingRoot.appendingPathComponent(
                IosZipArchiveExtractor.verifiedMarkerFileName,
                isDirectory: false
            )
            guard let markerData = "\(normalizedSha256)\n".data(using: .utf8) else {
                return IosAtomicCommitResult(
                    installedPath: nil,
                    errorMessage: "Không thể mã hóa mã kiểm tra SHA-256."
                )
            }
            try markerData.write(to: markerUrl, options: [.atomic])

            try IosMediaStorage.excludeFromBackup(stagingRoot)

            if fm.fileExists(atPath: backupUrl.path) {
                try fm.removeItem(at: backupUrl)
            }

            if fm.fileExists(atPath: finalUrl.path) {
                do {
                    _ = try fm.replaceItemAt(
                        finalUrl,
                        withItemAt: stagingRoot,
                        backupItemName: nil,
                        options: [.usingNewMetadataOnly]
                    )
                } catch {
                    try fm.moveItem(at: finalUrl, to: backupUrl)
                    movedFinalToBackup = true
                    try fm.moveItem(at: stagingRoot, to: finalUrl)
                    try? fm.removeItem(at: backupUrl)
                    movedFinalToBackup = false
                }
            } else {
                try fm.moveItem(at: stagingRoot, to: finalUrl)
            }

            try IosMediaStorage.excludeFromBackup(finalUrl)
            return IosAtomicCommitResult(installedPath: finalUrl.path, errorMessage: nil)
        } catch {
            if movedFinalToBackup && !fm.fileExists(atPath: finalUrl.path) && fm.fileExists(atPath: backupUrl.path) {
                try? fm.moveItem(at: backupUrl, to: finalUrl)
            }
            return IosAtomicCommitResult(installedPath: nil, errorMessage: error.localizedDescription)
        }
    }

    func deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Bool,
        deletePart: Bool
    ) {
        if deleteInstalled {
            try? FileManager.default.removeItem(at: installedFileUrl(descriptor: descriptor))
        }
        if deleteInstalled || deletePart {
            try? FileManager.default.removeItem(at: extractingDirUrl(descriptor: descriptor))
        }
        if deletePart {
            try? FileManager.default.removeItem(at: partFileUrl(descriptor: descriptor))
            try? FileManager.default.removeItem(at: multiFileStagingDirUrl(descriptor: descriptor))
        }
    }

    private func computeFileSha256Hex(
        at targetUrl: URL,
        cancellation: TransferCancellationToken?
    ) -> String? {
        #if canImport(CryptoKit)
        do {
            let handle = try FileHandle(forReadingFrom: targetUrl)
            defer { try? handle.close() }
            var hasher = SHA256()
            while true {
                if cancellation?.isCancelled == true {
                    return nil
                }
                let chunk = try handle.read(upToCount: Self.hashBufferBytes) ?? Data()
                if chunk.isEmpty { break }
                hasher.update(data: chunk)
            }
            if cancellation?.isCancelled == true {
                return nil
            }
            let digest = hasher.finalize()
            return digest.map { String(format: "%02x", $0) }.joined()
        } catch {
            return nil
        }
        #else
        return nil
        #endif
    }

    private func ensureStorageDirExcluded() throws {
        try FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        try IosMediaStorage.excludeFromBackup(storageDir)
    }

    private func installedFileUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent(descriptor.localFileName)
    }

    private func extractingDirUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent(
            "\(descriptor.localFileName)\(IosZipArchiveExtractor.stagingSuffix)",
            isDirectory: true
        )
    }

    private func multiFileStagingDirUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent(
            "\(descriptor.localFileName)\(Self.multiFileStagingSuffix)",
            isDirectory: true
        )
    }

    private func partFileUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent("\(descriptor.localFileName).part")
    }

    private func validateStagedRelativePath(_ rawPath: String) -> String? {
        guard !rawPath.isEmpty else { return nil }
        if rawPath.utf8.contains(0) { return nil }
        if rawPath.hasPrefix("/") || rawPath.hasSuffix("/") || rawPath.contains("\\") {
            return nil
        }
        let components = rawPath.split(separator: "/", omittingEmptySubsequences: false)
        guard !components.isEmpty else { return nil }
        for segment in components {
            if segment.isEmpty || segment == "." || segment == ".." || segment.contains(":") {
                return nil
            }
            if segment == IosZipArchiveExtractor.verifiedMarkerFileName
                || segment == IosOnnxSpeechPackManifest.manifestFileName {
                return nil
            }
        }
        return components.map(String.init).joined(separator: "/")
    }

    private func resolveSafeStagedFileUrl(
        root: URL,
        relativePath: String,
        checkSymlinks: Bool
    ) -> URL? {
        guard let safePath = validateStagedRelativePath(relativePath) else {
            return nil
        }
        let baseRoot = checkSymlinks
            ? root.resolvingSymlinksInPath().standardizedFileURL
            : root.standardizedFileURL
        let rootPrefix = baseRoot.path.hasSuffix("/")
            ? baseRoot.path
            : baseRoot.path + "/"
        let candidate = baseRoot
            .appendingPathComponent(safePath, isDirectory: false)
            .standardizedFileURL
        guard candidate.path.hasPrefix(rootPrefix) else {
            return nil
        }
        if checkSymlinks {
            guard isWithinCanonicalRoot(target: candidate, root: baseRoot),
                  !isSymbolicLink(at: candidate) else {
                return nil
            }
        }
        return candidate
    }

    private func isWithinCanonicalRoot(target: URL, root: URL) -> Bool {
        let canonicalRoot = root.resolvingSymlinksInPath().standardizedFileURL.path
        let canonicalPrefix = canonicalRoot.hasSuffix("/") ? canonicalRoot : canonicalRoot + "/"
        let resolvedTarget = target.resolvingSymlinksInPath().standardizedFileURL.path
        return resolvedTarget == canonicalRoot || resolvedTarget.hasPrefix(canonicalPrefix)
    }

    private func isDirectory(at url: URL) -> Bool {
        var isDir: ObjCBool = false
        return FileManager.default.fileExists(atPath: url.path, isDirectory: &isDir) && isDir.boolValue
    }

    private func isSymbolicLink(at url: URL) -> Bool {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let fileType = attrs[.type] as? FileAttributeType else {
            return false
        }
        return fileType == .typeSymbolicLink
    }

    private func isRegularFile(at url: URL) -> Bool {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let fileType = attrs[.type] as? FileAttributeType else {
            return false
        }
        return fileType == .typeRegular
    }

    private func fileSizeBytes(at url: URL) -> Int64 {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.int64Value else {
            return 0
        }
        return max(0, size)
    }

    private func recursiveDirectoryFileBytes(at directoryUrl: URL) -> Int64 {
        guard let enumerator = FileManager.default.enumerator(
            at: directoryUrl,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey],
            options: [.skipsHiddenFiles]
        ) else {
            return 0
        }
        var total: Int64 = 0
        for case let fileUrl as URL in enumerator {
            guard let values = try? fileUrl.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
                  values.isRegularFile == true,
                  let size = values.fileSize,
                  size > 0 else {
                continue
            }
            total += Int64(size)
        }
        return total
    }
}

// MARK: - Thin iOS Native LiteRT-LM Runtime, Image Resizer & Local Media Seams

/// Hook satisfied by a native Swift LiteRT-LM engine (e.g., `#if canImport(LiteRTLM)` on
/// physical Xcode builds) or a test double returning raw Gemma 4 bilingual JSON output.
typealias LiteRtSwiftEngineHandler = (
    _ modelUrl: URL,
    _ prompt: String,
    _ photoData: Data?,
    _ audioData: Data?,
    _ askId: String
) async throws -> String

/// Streaming hook delivering live token chunks as LiteRT-LM decodes on physical iOS devices.
typealias LiteRtSwiftStreamingEngineHandler = (
    _ modelUrl: URL,
    _ prompt: String,
    _ photoData: Data?,
    _ audioData: Data?,
    _ askId: String,
    _ onChunk: @escaping (String) -> Void
) async throws -> String

struct IosSpeechDictationResult {
    let transcript: String?
    let usedOnDeviceAsr: Bool
    let shouldFallbackToAudioCapture: Bool
}

enum IosSpeechAuthorizationState: Equatable {
    case authorized
    case notDetermined
    case denied
    case unavailable
}

/// Native iOS on-device `SFSpeechRecognizer` dictation bridge (ADR-0007).
/// Emits live partial transcripts and ~1.5s silence auto-stop, and signals automatic
/// fallback to `IosAudioRecorderAdapter` + Gemma 4 multimodal audio when offline ASR is unavailable.
@MainActor
@Observable
final class IosSpeechRecognizerAdapter: NSObject {
    var isListening: Bool = false
    var partialTranscript: String = ""
    var normalizedRmsLevel: Float = 0
    var isOnDeviceAvailable: Bool = false
    var authorizationState: IosSpeechAuthorizationState = .unavailable

    #if canImport(Speech) && os(iOS)
    @ObservationIgnored private let audioEngine = AVAudioEngine()
    @ObservationIgnored private var recognitionRequest: SFSpeechAudioBufferRecognitionRequest?
    @ObservationIgnored private var recognitionTask: SFSpeechRecognitionTask?
    #endif
    @ObservationIgnored private var silenceTimer: Timer?
    @ObservationIgnored private var activeCallback: ((IosSpeechDictationResult) -> Void)?
    @ObservationIgnored private var activePartialCallback: ((String) -> Void)?
    @ObservationIgnored private var activeRmsCallback: ((Float) -> Void)?
    @ObservationIgnored private var completedSession: Bool = false

    override init() {
        super.init()
        refreshAvailability()
    }

    func supportsOnDeviceRecognition(localeIdentifier: String = "vi-VN") -> Bool {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        guard let recognizer = SFSpeechRecognizer(locale: Locale(identifier: localeIdentifier)) else {
            return false
        }
        return recognizer.isAvailable && recognizer.supportsOnDeviceRecognition
        #else
        return false
        #endif
    }

    func isAvailable(language: LanguageCode, isOnline: Bool = false) -> Bool {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        let tag: String = {
            switch language {
            case .vi: return "vi-VN"
            case .en: return "en-US"
            case .ja: return "ja-JP"
            case .ko: return "ko-KR"
            case .zh: return "zh-CN"
            case .fr: return "fr-FR"
            default: return "vi-VN"
            }
        }()
        guard let recognizer = SFSpeechRecognizer(locale: Locale(identifier: tag)),
              recognizer.isAvailable else {
            return false
        }
        return recognizer.supportsOnDeviceRecognition || isOnline
        #else
        return false
        #endif
    }

    func refreshAvailability(localeIdentifier: String = "vi-VN") {
        isOnDeviceAvailable = supportsOnDeviceRecognition(localeIdentifier: localeIdentifier)
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        switch SFSpeechRecognizer.authorizationStatus() {
        case .authorized:
            authorizationState = .authorized
        case .notDetermined:
            authorizationState = .notDetermined
        case .denied, .restricted:
            authorizationState = .denied
        @unknown default:
            authorizationState = .unavailable
        }
        #else
        authorizationState = .unavailable
        #endif
    }

    func requestAuthorization(completion: @escaping (Bool) -> Void = { _ in }) {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        SFSpeechRecognizer.requestAuthorization { [weak self] status in
            Task { @MainActor [weak self] in
                self?.refreshAvailability()
                completion(status == .authorized)
            }
        }
        #else
        authorizationState = .unavailable
        completion(false)
        #endif
    }

    func startListening(
        localeIdentifier: String = "vi-VN",
        onPartial: ((String) -> Void)? = nil,
        onRmsChanged: ((Float) -> Void)? = nil,
        onResult: @escaping (IosSpeechDictationResult) -> Void
    ) -> Bool {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        guard SFSpeechRecognizer.authorizationStatus() == .authorized,
              let recognizer = SFSpeechRecognizer(locale: Locale(identifier: localeIdentifier)),
              recognizer.isAvailable else {
            return false
        }
        stopInternal()
        completedSession = false
        activeCallback = onResult
        activePartialCallback = onPartial
        activeRmsCallback = onRmsChanged
        partialTranscript = ""
        normalizedRmsLevel = 0

        let request = SFSpeechAudioBufferRecognitionRequest()
        request.shouldReportPartialResults = true
        if recognizer.supportsOnDeviceRecognition {
            request.requiresOnDeviceRecognition = true
        }
        recognitionRequest = request

        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)
            let inputNode = audioEngine.inputNode
            let format = inputNode.outputFormat(forBus: 0)
            inputNode.removeTap(onBus: 0)
            inputNode.installTap(onBus: 0, bufferSize: 1024, format: format) { [weak self] buffer, _ in
                request.append(buffer)
                let level = Self.computeBufferLevel(buffer)
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    self.normalizedRmsLevel = level
                    self.activeRmsCallback?(level)
                }
            }
            audioEngine.prepare()
            try audioEngine.start()
            isListening = true

            recognitionTask = recognizer.recognitionTask(with: request) { [weak self] result, error in
                Task { @MainActor [weak self] in
                    guard let self else { return }
                    if let result {
                        let text = result.bestTranscription.formattedString.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !text.isEmpty {
                            self.partialTranscript = text
                            self.activePartialCallback?(text)
                            self.resetSilenceTimer(usedOnDevice: recognizer.supportsOnDeviceRecognition)
                        }
                        if result.isFinal {
                            self.finishSession(
                                IosSpeechDictationResult(
                                    transcript: text.isEmpty ? nil : text,
                                    usedOnDeviceAsr: recognizer.supportsOnDeviceRecognition,
                                    shouldFallbackToAudioCapture: text.isEmpty
                                )
                            )
                        }
                    } else if error != nil {
                        let text = self.partialTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
                        self.finishSession(
                            IosSpeechDictationResult(
                                transcript: text.isEmpty ? nil : text,
                                usedOnDeviceAsr: recognizer.supportsOnDeviceRecognition,
                                shouldFallbackToAudioCapture: text.isEmpty
                            )
                        )
                    }
                }
            }
            return true
        } catch {
            stopInternal()
            return false
        }
        #else
        return false
        #endif
    }

    func stopListening() {
        let text = partialTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
        finishSession(
            IosSpeechDictationResult(
                transcript: text.isEmpty ? nil : text,
                usedOnDeviceAsr: isOnDeviceAvailable,
                shouldFallbackToAudioCapture: text.isEmpty
            )
        )
    }

    func cancel() {
        completedSession = true
        activeCallback = nil
        activePartialCallback = nil
        activeRmsCallback = nil
        stopInternal()
    }

    private func resetSilenceTimer(usedOnDevice: Bool) {
        silenceTimer?.invalidate()
        silenceTimer = Timer.scheduledTimer(withTimeInterval: 1.5, repeats: false) { [weak self] _ in
            Task { @MainActor [weak self] in
                guard let self, self.isListening else { return }
                let text = self.partialTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
                self.finishSession(
                    IosSpeechDictationResult(
                        transcript: text.isEmpty ? nil : text,
                        usedOnDeviceAsr: usedOnDevice,
                        shouldFallbackToAudioCapture: text.isEmpty
                    )
                )
            }
        }
    }

    private func finishSession(_ result: IosSpeechDictationResult) {
        guard !completedSession else { return }
        completedSession = true
        let callback = activeCallback
        activeCallback = nil
        activePartialCallback = nil
        activeRmsCallback = nil
        stopInternal()
        callback?(result)
    }

    private func stopInternal() {
        var wasActive = isListening
        silenceTimer?.invalidate()
        silenceTimer = nil
        activePartialCallback = nil
        activeRmsCallback = nil
        #if canImport(Speech) && os(iOS)
        if audioEngine.isRunning {
            wasActive = true
            audioEngine.stop()
            audioEngine.inputNode.removeTap(onBus: 0)
        }
        if recognitionRequest != nil || recognitionTask != nil {
            wasActive = true
        }
        recognitionRequest?.endAudio()
        recognitionRequest = nil
        recognitionTask?.cancel()
        recognitionTask = nil
        #endif
        isListening = false
        normalizedRmsLevel = 0
        if wasActive {
            IosAudioSessionHelper.restoreAmbientPlaybackCategory()
        }
    }

    #if canImport(Speech) && os(iOS)
    private static func computeBufferLevel(_ buffer: AVAudioPCMBuffer) -> Float {
        guard let channelData = buffer.floatChannelData?[0] else { return 0 }
        let frameLength = Int(buffer.frameLength)
        guard frameLength > 0 else { return 0 }
        var sumSquares: Float = 0
        for idx in 0..<frameLength {
            let s = channelData[idx]
            sumSquares += s * s
        }
        let rms = sqrt(sumSquares / Float(frameLength))
        return min(1, max(0, rms * 4.0))
    }
    #endif
}

/// Local media file reader & `KotlinByteArray` codec shared across photo and ADR-0007 audio seams.
enum IosLocalMediaLoader {
    static func loadBytes(uriString: String) -> KotlinByteArray? {
        guard let data = readLocalFileData(uriString: uriString), !data.isEmpty else {
            return nil
        }
        return kotlinByteArray(from: data)
    }

    static func readLocalFileData(uriString: String) -> Data? {
        let trimmed = uriString.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !trimmed.lowercased().hasPrefix("demo://") else {
            return nil
        }
        if let url = URL(string: trimmed), url.isFileURL {
            return try? Data(contentsOf: url)
        }
        if FileManager.default.fileExists(atPath: trimmed) {
            return try? Data(contentsOf: URL(fileURLWithPath: trimmed))
        }
        return nil
    }

    static func data(from bytes: KotlinByteArray) -> Data {
        let count = Int(bytes.size)
        guard count > 0 else { return Data() }
        var data = Data(count: count)
        data.withUnsafeMutableBytes { rawBuffer in
            let typed = rawBuffer.bindMemory(to: Int8.self)
            for idx in 0..<count {
                typed[idx] = bytes.get(index: Int32(idx))
            }
        }
        return data
    }

    static func kotlinByteArray(from data: Data) -> KotlinByteArray {
        let count = data.count
        let kotlinBytes = KotlinByteArray(size: Int32(count))
        guard count > 0 else { return kotlinBytes }
        data.withUnsafeBytes { rawBuffer in
            let typed = rawBuffer.bindMemory(to: Int8.self)
            for idx in 0..<count {
                kotlinBytes.set(index: Int32(idx), value: typed[idx])
            }
        }
        return kotlinBytes
    }
}

/// Thin 5-method native iOS LiteRT-LM runtime adapter behind KMP `IosNativeLiteRtRuntimeBridge`.
/// Shared KMP `LiteRtOnDeviceInferencePort` owns all 8 multimodal orchestration steps above this seam.
final class IosNativeLiteRtRuntimeAdapter: NSObject, IosNativeLiteRtRuntimeBridge {
    private let engineHandler: LiteRtSwiftEngineHandler?
    private let streamingEngineHandler: LiteRtSwiftStreamingEngineHandler?
    private let lock = NSLock()
    private var activeTasks: [String: (token: UUID, task: Task<Void, Never>)] = [:]
    private var cancelledAskIds: Set<String> = []
    private var cancelledAskOrder: [String] = []
    private static let maxCancelledAskIds: Int = 128
    private var closed: Bool = false

    init(
        engineHandler: LiteRtSwiftEngineHandler? = nil,
        streamingEngineHandler: LiteRtSwiftStreamingEngineHandler? = nil
    ) {
        self.engineHandler = engineHandler
        self.streamingEngineHandler = streamingEngineHandler
        super.init()
    }

    func prewarm(modelPath: String, completion: @escaping () -> Void) {
        let modelUrl = Self.fileUrl(for: modelPath)
        Task.detached(priority: .utility) { [weak self] in
            defer { completion() }
            guard let self, !self.isClosed() else { return }
            guard FileManager.default.isReadableFile(atPath: modelUrl.path) else { return }
            if let handle = try? FileHandle(forReadingFrom: modelUrl) {
                _ = try? handle.read(upToCount: 4096)
                try? handle.close()
            }
        }
    }

    func generateStreaming(
        modelPath: String,
        prompt: String,
        photoBytes: KotlinByteArray?,
        audioBytes: KotlinByteArray?,
        askId: String,
        onChunk: @escaping (String) -> Void,
        onComplete: @escaping (String?, String?) -> Void
    ) {
        guard let activeStreamHandler = resolveStreamingEngineHandler() else {
            if consumePreCancellation(askId) {
                onComplete(nil, "Engine request cancelled")
            } else {
                onComplete(nil, "LiteRT-LM native engine unavailable on this iOS runtime")
            }
            return
        }

        let modelUrl = Self.fileUrl(for: modelPath)
        if streamingEngineHandler == nil && engineHandler == nil &&
            !FileManager.default.isReadableFile(atPath: modelUrl.path) {
            onComplete(nil, "Offline model file is not readable at \(modelUrl.path)")
            return
        }

        let photoData = photoBytes.flatMap { bytes -> Data? in
            let data = IosLocalMediaLoader.data(from: bytes)
            return data.isEmpty ? nil : data
        }
        let audioData = audioBytes.flatMap { bytes -> Data? in
            let data = IosLocalMediaLoader.data(from: bytes)
            return data.isEmpty ? nil : data
        }

        let taskToken = UUID()
        lock.lock()
        if closed || removeCancelledAskIdLocked(askId) {
            lock.unlock()
            onComplete(nil, "Engine request cancelled")
            return
        }

        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else {
                onComplete(nil, "LiteRT-LM native runtime released")
                return
            }
            defer {
                self.finishTask(for: askId, token: taskToken)
            }
            if Task.isCancelled || self.isCancelledOrClosed(askId) {
                onComplete(nil, "Engine request cancelled")
                return
            }

            do {
                let fullOutput = try await activeStreamHandler(modelUrl, prompt, photoData, audioData, askId) { chunk in
                    guard !chunk.isEmpty, !self.isCancelledOrClosed(askId) else { return }
                    onChunk(chunk)
                }
                if Task.isCancelled || self.isCancelledOrClosed(askId) {
                    onComplete(nil, "Engine request cancelled")
                } else {
                    onComplete(fullOutput, nil)
                }
            } catch is CancellationError {
                onComplete(nil, "Engine request cancelled")
            } catch {
                if self.isCancelledOrClosed(askId) {
                    onComplete(nil, "Engine request cancelled")
                } else {
                    onComplete(nil, error.localizedDescription)
                }
            }
        }
        activeTasks[askId] = (token: taskToken, task: task)
        lock.unlock()
    }

    func runBenchmark(
        modelPath: String,
        prompt: String,
        askId: String,
        completion: @escaping (NativeBenchmarkSample?) -> Void
    ) {
        let modelUrl = Self.fileUrl(for: modelPath)
        guard FileManager.default.isReadableFile(atPath: modelUrl.path),
              let activeHandler = resolveEngineHandler() else {
            completion(nil)
            return
        }

        let taskToken = UUID()
        lock.lock()
        if closed || removeCancelledAskIdLocked(askId) {
            lock.unlock()
            completion(nil)
            return
        }

        let task = Task.detached(priority: .utility) { [weak self] in
            guard let self else {
                completion(nil)
                return
            }
            defer {
                self.finishTask(for: askId, token: taskToken)
            }
            if Task.isCancelled || self.isCancelledOrClosed(askId) {
                completion(nil)
                return
            }

            let start = Date()
            do {
                let output = try await activeHandler(modelUrl, prompt, nil, nil, askId)
                if Task.isCancelled || self.isCancelledOrClosed(askId) {
                    completion(nil)
                    return
                }
                let elapsedMs = max(Int64(1), Int64(Date().timeIntervalSince(start) * 1000))
                let ramMb = Int32(max(256, ProcessInfo.processInfo.physicalMemory / (1024 * 1024 * 4)))
                completion(
                    NativeBenchmarkSample(
                        outputText: output,
                        wallElapsedMs: elapsedMs,
                        ramUsedMb: ramMb,
                        initTimeMs: nil,
                        ttftMs: nil,
                        prefillTokensPerSec: nil,
                        decodeTokensPerSec: nil
                    )
                )
            } catch {
                completion(nil)
            }
        }
        activeTasks[askId] = (token: taskToken, task: task)
        lock.unlock()
    }

    func cancel(askId: String) {
        lock.lock()
        recordCancelledAskIdLocked(askId)
        let running = activeTasks.removeValue(forKey: askId)?.task
        lock.unlock()
        running?.cancel()
    }

    func close() {
        lock.lock()
        closed = true
        let tasks = activeTasks.values.map(\.task)
        activeTasks.removeAll()
        cancelledAskIds.removeAll()
        cancelledAskOrder.removeAll()
        lock.unlock()
        for task in tasks {
            task.cancel()
        }
    }

    private func resolveStreamingEngineHandler() -> LiteRtSwiftStreamingEngineHandler? {
        if let injectedStream = streamingEngineHandler {
            return injectedStream
        }
        if let fallback = resolveEngineHandler() {
            return { modelUrl, prompt, photoData, audioData, askId, onChunk in
                let full = try await fallback(modelUrl, prompt, photoData, audioData, askId)
                if !full.isEmpty {
                    onChunk(full)
                }
                return full
            }
        }
        return nil
    }

    private func resolveEngineHandler() -> LiteRtSwiftEngineHandler? {
        if let injected = engineHandler {
            return injected
        }
        if let injectedStream = streamingEngineHandler {
            return { modelUrl, prompt, photoData, audioData, askId in
                try await injectedStream(modelUrl, prompt, photoData, audioData, askId) { _ in }
            }
        }
        #if canImport(LiteRTLM) && !targetEnvironment(simulator)
        return { modelUrl, prompt, photoData, audioData, askId in
            try await Self.runLinkedLiteRtLm(
                modelUrl: modelUrl,
                prompt: prompt,
                photoData: photoData,
                audioData: audioData,
                askId: askId
            )
        }
        #else
        return nil
        #endif
    }

    #if canImport(LiteRTLM) && !targetEnvironment(simulator)
    private static func runLinkedLiteRtLm(
        modelUrl: URL,
        prompt: String,
        photoData: Data?,
        audioData: Data?,
        askId: String
    ) async throws -> String {
        throw NSError(
            domain: "com.wordway.litert",
            code: 501,
            userInfo: [
                NSLocalizedDescriptionKey:
                    "Link physical LiteRTLM Swift engine handler for \(modelUrl.lastPathComponent) (askId=\(askId))"
            ]
        )
    }
    #endif

    private static func fileUrl(for path: String) -> URL {
        if let url = URL(string: path), url.isFileURL {
            return url
        }
        return URL(fileURLWithPath: path)
    }

    private func consumePreCancellation(_ askId: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return closed || removeCancelledAskIdLocked(askId)
    }

    private func isClosed() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return closed
    }

    private func isCancelledOrClosed(_ askId: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return closed || cancelledAskIds.contains(askId)
    }

    private func finishTask(for askId: String, token: UUID) {
        lock.lock()
        if activeTasks[askId]?.token == token {
            activeTasks.removeValue(forKey: askId)
        }
        _ = removeCancelledAskIdLocked(askId)
        lock.unlock()
    }

    private func recordCancelledAskIdLocked(_ askId: String) {
        if cancelledAskIds.insert(askId).inserted {
            cancelledAskOrder.append(askId)
            while cancelledAskOrder.count > Self.maxCancelledAskIds {
                let evicted = cancelledAskOrder.removeFirst()
                cancelledAskIds.remove(evicted)
            }
        }
    }

    private func removeCancelledAskIdLocked(_ askId: String) -> Bool {
        guard cancelledAskIds.remove(askId) != nil else { return false }
        if let idx = cancelledAskOrder.firstIndex(of: askId) {
            cancelledAskOrder.remove(at: idx)
        }
        return true
    }
}

/// Thin OS image downscaling & JPEG transcoding adapter behind KMP `ImageResizerPort`.
/// Shared KMP `LiteRtOnDeviceInferencePort` owns `BatterySaver` sizing policy (`384 px` vs `448 px`,
/// JPEG 80) and `JPEG`/`PNG`/`BMP` magic-byte validation.
final class IosImageResizerAdapter: NSObject, ImageResizerPort {
    func resizeToJpeg(
        rawBytes: KotlinByteArray,
        maxLongEdgePx: Int32,
        jpegQuality: Int32
    ) -> KotlinByteArray? {
        guard rawBytes.size > 0 else { return nil }
        #if canImport(UIKit)
        let data = IosLocalMediaLoader.data(from: rawBytes)
        guard !data.isEmpty else { return nil }
        let maxLongEdge = CGFloat(max(1, maxLongEdgePx))
        if let image = UIImage(data: data) {
            let maxDim = max(image.size.width * image.scale, image.size.height * image.scale)
            if LiteRtOnDeviceInferencePort.companion.isSupportedLiteRtImageBytes(bytes: rawBytes),
               maxDim <= maxLongEdge {
                return rawBytes
            }
            let targetSize = IosPhotoCompressor.computeTargetSize(size: image.size, maxLongEdge: maxLongEdge)
            let format = UIGraphicsImageRendererFormat.default()
            format.scale = 1.0
            let renderer = UIGraphicsImageRenderer(size: targetSize, format: format)
            let resized = renderer.image { _ in
                image.draw(in: CGRect(origin: .zero, size: targetSize))
            }
            let quality = max(0.0, min(1.0, CGFloat(jpegQuality) / 100.0))
            guard let jpegData = resized.jpegData(compressionQuality: quality), !jpegData.isEmpty else {
                return nil
            }
            return IosLocalMediaLoader.kotlinByteArray(from: jpegData)
        }
        #endif
        return LiteRtOnDeviceInferencePort.companion.isSupportedLiteRtImageBytes(bytes: rawBytes)
            ? rawBytes
            : nil
    }
}

// MARK: - On-Device Die-Cut Sticker Cutout Processor (iOS Vision Subject Lift / MagicTouch Parity)

/// Extracts the primary foreground object into a transparent die-cut PNG sticker with a crisp
/// white contour (`sticker-obj-<uuid>.png`) matching Android `AndroidMagicTouchStickerProcessor`.
enum IosMagicTouchStickerProcessor {
    static func isStickerPhotoUri(_ uri: String?) -> Bool {
        guard let trimmed = uri?.trimmingCharacters(in: .whitespacesAndNewlines),
              !trimmed.isEmpty else {
            return false
        }
        let lower = trimmed.lowercased()
        let fileName = (URL(string: trimmed)?.lastPathComponent ?? (trimmed as NSString).lastPathComponent)
            .lowercased()
        return (fileName.hasPrefix("sticker-") || lower.contains("sticker-obj-")) && lower.hasSuffix(".png")
    }

    #if canImport(UIKit) && canImport(Vision) && canImport(CoreImage)
    private static func cgOrientation(for orientation: UIImage.Orientation) -> CGImagePropertyOrientation {
        switch orientation {
        case .up: return .up
        case .down: return .down
        case .left: return .left
        case .right: return .right
        case .upMirrored: return .upMirrored
        case .downMirrored: return .downMirrored
        case .leftMirrored: return .leftMirrored
        case .rightMirrored: return .rightMirrored
        @unknown default: return .up
        }
    }

    private static func computeMaskBounds(
        maskBuffer: CVPixelBuffer,
        extent: CGRect
    ) -> CGRect? {
        CVPixelBufferLockBaseAddress(maskBuffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(maskBuffer, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(maskBuffer) else { return nil }
        let width = CVPixelBufferGetWidth(maskBuffer)
        let height = CVPixelBufferGetHeight(maskBuffer)
        let bytesPerRow = CVPixelBufferGetBytesPerRow(maskBuffer)
        guard width > 0, height > 0 else { return nil }

        let pixelFormat = CVPixelBufferGetPixelFormatType(maskBuffer)
        let step = max(1, min(width, height) / 512)
        var minX = width
        var minY = height
        var maxX = -1
        var maxY = -1

        if pixelFormat == kCVPixelFormatType_OneComponent32Float {
            for y in stride(from: 0, to: height, by: step) {
                let rowPtr = base.advanced(by: y * bytesPerRow)
                    .assumingMemoryBound(to: Float32.self)
                for x in stride(from: 0, to: width, by: step) {
                    if rowPtr[x] > 0.15 {
                        if x < minX { minX = x }
                        if x > maxX { maxX = x }
                        if y < minY { minY = y }
                        if y > maxY { maxY = y }
                    }
                }
            }
        } else if pixelFormat == kCVPixelFormatType_OneComponent8 {
            for y in stride(from: 0, to: height, by: step) {
                let rowPtr = base.advanced(by: y * bytesPerRow)
                    .assumingMemoryBound(to: UInt8.self)
                for x in stride(from: 0, to: width, by: step) {
                    if rowPtr[x] > 38 {
                        if x < minX { minX = x }
                        if x > maxX { maxX = x }
                        if y < minY { minY = y }
                        if y > maxY { maxY = y }
                    }
                }
            }
        } else {
            NSLog("[WordwaySticker] Unsupported mask pixel format: %u", pixelFormat)
            return nil
        }

        guard maxX >= minX, maxY >= minY else { return nil }
        let scaleX = extent.width / CGFloat(width)
        let scaleY = extent.height / CGFloat(height)
        let ciX = extent.origin.x + CGFloat(minX) * scaleX
        let ciW = CGFloat(min(width, maxX + step) - minX) * scaleX
        let topY = CGFloat(minY) * scaleY
        let bottomY = CGFloat(min(height, maxY + step)) * scaleY
        let ciY = extent.origin.y + (extent.height - bottomY)
        let ciH = max(1, bottomY - topY)
        let rect = CGRect(x: ciX, y: ciY, width: ciW, height: ciH).intersection(extent)
        return rect.isEmpty ? nil : rect
    }
    #endif

    static func segmentToSticker(
        sourceUriString: String?,
        tapNormalizedX: CGFloat = 0.5,
        tapNormalizedY: CGFloat = 0.5,
        batterySaver: Bool = false
    ) async -> String? {
        guard let raw = sourceUriString?.trimmingCharacters(in: .whitespacesAndNewlines),
              !raw.isEmpty,
              !raw.lowercased().hasPrefix("demo://") else {
            return nil
        }

        if isStickerPhotoUri(raw) {
            NSLog("[WordwaySticker] Skipping re-segmentation on existing sticker PNG")
            return raw
        }

        #if canImport(UIKit) && canImport(Vision) && canImport(CoreImage)
        guard #available(iOS 17.0, *) else { return nil }
        return await Task.detached(priority: .userInitiated) {
            let fileUrl: URL? = {
                if let url = URL(string: raw), url.isFileURL { return url }
                if FileManager.default.fileExists(atPath: raw) { return URL(fileURLWithPath: raw) }
                return nil
            }()
            guard let url = fileUrl,
                  let sourceImage = UIImage(contentsOfFile: url.path) else {
                NSLog("[WordwaySticker] Unable to load source UIImage from URI")
                return nil
            }

            let ciContext = CIContext(options: [.useSoftwareRenderer: false])
            let ciSource: CIImage
            let handler: VNImageRequestHandler
            if sourceImage.imageOrientation == .up, let uprightCg = sourceImage.cgImage {
                ciSource = CIImage(cgImage: uprightCg)
                handler = VNImageRequestHandler(cgImage: uprightCg, orientation: .up, options: [:])
            } else {
                guard let rawCi = CIImage(image: sourceImage) else {
                    NSLog("[WordwaySticker] Failed to construct CIImage for %@", url.lastPathComponent)
                    return nil
                }
                let orientedCi = rawCi.oriented(Self.cgOrientation(for: sourceImage.imageOrientation))
                let zeroedCi = orientedCi.extent.origin == .zero
                    ? orientedCi
                    : orientedCi.transformed(
                        by: CGAffineTransform(
                            translationX: -orientedCi.extent.origin.x,
                            y: -orientedCi.extent.origin.y
                        )
                    )
                if let uprightCg = ciContext.createCGImage(zeroedCi, from: zeroedCi.extent) {
                    ciSource = CIImage(cgImage: uprightCg)
                    handler = VNImageRequestHandler(cgImage: uprightCg, orientation: .up, options: [:])
                } else {
                    ciSource = zeroedCi
                    handler = VNImageRequestHandler(ciImage: zeroedCi, options: [:])
                }
            }

            let request = VNGenerateForegroundInstanceMaskRequest()
            do {
                try handler.perform([request])
                guard let observation = request.results?.first else {
                    NSLog("[WordwaySticker] Vision returned no foreground mask observation for %@", url.lastPathComponent)
                    return nil
                }
                let allInstances = observation.allInstances
                guard !allInstances.isEmpty else {
                    NSLog("[WordwaySticker] Vision found 0 foreground instances for %@", url.lastPathComponent)
                    return nil
                }

                // Prefer the instance under the learner's upright focus tap point (0.5, 0.5 default).
                let chosenInstances: IndexSet = {
                    let instanceMap = observation.instanceMask
                    CVPixelBufferLockBaseAddress(instanceMap, .readOnly)
                    defer { CVPixelBufferUnlockBaseAddress(instanceMap, .readOnly) }
                    let w = CVPixelBufferGetWidth(instanceMap)
                    let h = CVPixelBufferGetHeight(instanceMap)
                    if let base = CVPixelBufferGetBaseAddress(instanceMap), w > 0, h > 0 {
                        let px = max(0, min(w - 1, Int(tapNormalizedX * CGFloat(w))))
                        let py = max(0, min(h - 1, Int(tapNormalizedY * CGFloat(h))))
                        let rowBytes = CVPixelBufferGetBytesPerRow(instanceMap)
                        let radius = max(1, min(w, h) / 20)
                        let probes = [
                            (px, py),
                            (max(0, px - radius), py),
                            (min(w - 1, px + radius), py),
                            (px, max(0, py - radius)),
                            (px, min(h - 1, py + radius)),
                        ]
                        for (sx, sy) in probes {
                            let label = Int(base.load(fromByteOffset: sy * rowBytes + sx, as: UInt8.self))
                            if label > 0 && allInstances.contains(label) {
                                return IndexSet(integer: label)
                            }
                        }
                    }
                    return allInstances
                }()

                let maskBuffer = try observation.generateScaledMaskForImage(forInstances: chosenInstances, from: handler)
                let ciMask = CIImage(cvPixelBuffer: maskBuffer)
                let extent = ciSource.extent
                guard let subjectBounds = Self.computeMaskBounds(maskBuffer: maskBuffer, extent: extent) else {
                    NSLog("[WordwaySticker] Foreground mask had empty bounds for %@", url.lastPathComponent)
                    return nil
                }

                // Isolate subject pixels with transparent background
                guard let blend = CIFilter(name: "CIBlendWithMask") else { return nil }
                blend.setValue(ciSource, forKey: kCIInputImageKey)
                blend.setValue(CIImage.empty(), forKey: kCIInputBackgroundImageKey)
                blend.setValue(ciMask, forKey: kCIInputMaskImageKey)
                guard let cutoutCi = blend.outputImage?.cropped(to: extent) else { return nil }

                // Build crisp white die-cut outline behind the cutout proportional to subject size
                let subjectMaxDim = max(subjectBounds.width, subjectBounds.height)
                let borderRadius = max(6.0, min(22.0, subjectMaxDim * 0.032))
                let dilatedMask: CIImage = {
                    guard let morph = CIFilter(name: "CIMorphologyMaximum") else { return ciMask }
                    morph.setValue(ciMask, forKey: kCIInputImageKey)
                    morph.setValue(borderRadius, forKey: kCIInputRadiusKey)
                    return morph.outputImage?.cropped(to: extent) ?? ciMask
                }()
                let whiteFill = CIImage(color: CIColor.white).cropped(to: extent)
                let whiteBorder: CIImage = {
                    guard let maskBlend = CIFilter(name: "CIBlendWithMask") else { return cutoutCi }
                    maskBlend.setValue(whiteFill, forKey: kCIInputImageKey)
                    maskBlend.setValue(CIImage.empty(), forKey: kCIInputBackgroundImageKey)
                    maskBlend.setValue(dilatedMask, forKey: kCIInputMaskImageKey)
                    return maskBlend.outputImage?.cropped(to: extent) ?? cutoutCi
                }()
                let stickerCi = cutoutCi.composited(over: whiteBorder)

                // Tight-crop around the foreground subject plus white outline/shadow padding
                let pad = ceil(borderRadius * 1.45) + 4.0
                let tightCropRect = subjectBounds.insetBy(dx: -pad, dy: -pad).intersection(extent)
                guard !tightCropRect.isEmpty,
                      let cgSticker = ciContext.createCGImage(stickerCi, from: tightCropRect) else {
                    NSLog("[WordwaySticker] Failed rendering tight-cropped sticker CGImage for %@", url.lastPathComponent)
                    return nil
                }
                let fullSticker = UIImage(cgImage: cgSticker)

                let sidePx: CGFloat = batterySaver ? 384 : 512
                let format = UIGraphicsImageRendererFormat.default()
                format.scale = 1.0
                format.opaque = false
                let renderer = UIGraphicsImageRenderer(size: CGSize(width: sidePx, height: sidePx), format: format)
                let finalPngImage = renderer.image { _ in
                    let aspect = fullSticker.size.width / max(1, fullSticker.size.height)
                    let fillSpan = sidePx * 0.90
                    let drawW: CGFloat = aspect >= 1 ? fillSpan : fillSpan * aspect
                    let drawH: CGFloat = aspect >= 1 ? fillSpan / aspect : fillSpan
                    let rect = CGRect(
                        x: (sidePx - drawW) / 2,
                        y: (sidePx - drawH) / 2,
                        width: drawW,
                        height: drawH
                    )
                    fullSticker.draw(in: rect)
                }
                guard let pngData = finalPngImage.pngData() else {
                    NSLog("[WordwaySticker] Failed PNG encoding for %@", url.lastPathComponent)
                    return nil
                }
                let dir = try IosMediaStorage.photosDirectory()
                let outUrl = dir.appendingPathComponent("sticker-obj-\(UUID().uuidString).png")
                try pngData.write(to: outUrl, options: .atomic)
                IosMediaStorage.excludeFromBackupBestEffort(outUrl)
                IosMediaStorage.pruneDirectory(
                    dir,
                    maxFiles: IosMediaStorage.maxPhotoFiles,
                    maxAgeSeconds: IosMediaStorage.photoTtlSeconds
                )
                return outUrl.absoluteString
            } catch {
                NSLog("[WordwaySticker] Vision segmentation failed for %@: %@", url.lastPathComponent, error.localizedDescription)
                return nil
            }
        }.value
        #else
        return nil
        #endif
    }
}
