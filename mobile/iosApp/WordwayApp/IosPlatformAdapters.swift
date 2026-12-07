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
    private let lock = NSLock()
    private var pendingCompletions: [ObjectIdentifier: () -> Void] = [:]
    var speechRate: Float = AVSpeechUtteranceDefaultSpeechRate
    var autoPlay: Bool = true
    var missingVoiceWarnings: [String] = []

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
        let tag = bcp47Tag(for: language)
        let utterance = AVSpeechUtterance(string: trimmed)
        if let voiceId, !voiceId.isEmpty, let matched = AVSpeechSynthesisVoice(identifier: voiceId) {
            utterance.voice = matched
        } else {
            utterance.voice = AVSpeechSynthesisVoice(language: tag)
        }
        let scaledRate = AVSpeechUtteranceDefaultSpeechRate * speechRate
        utterance.rate = max(AVSpeechUtteranceMinimumSpeechRate, min(AVSpeechUtteranceMaximumSpeechRate, scaledRate))
        let key = ObjectIdentifier(utterance)
        lock.lock()
        pendingCompletions[key] = completion
        lock.unlock()
        synthesizer.speak(utterance)
    }

    func speak(text: String, language: LanguageCode, slow: Bool = false) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let tag = bcp47Tag(for: language)
        if AVSpeechSynthesisVoice(language: tag) == nil {
            let langName = WordwayDisplayLabels.shared.languageNameVi(language: language)
            let warning = "Thiết bị chưa có giọng đọc cho \(langName); đang dùng giọng mặc định."
            if !missingVoiceWarnings.contains(warning) {
                missingVoiceWarnings.append(warning)
            }
        }

        let utterance = AVSpeechUtterance(string: trimmed)
        utterance.voice = AVSpeechSynthesisVoice(language: tag)
        utterance.rate = slow ? (AVSpeechUtteranceDefaultSpeechRate * 0.75) : speechRate
        synthesizer.speak(utterance)
    }

    func speakResponse(_ response: Response, slow: Bool = false) {
        stop()
        for segment in response.segments {
            speak(text: segment.text, language: segment.lang, slow: slow)
        }
    }

    func speakWordByWord(text: String, language: LanguageCode) {
        stop()
        for token in text.split(whereSeparator: { $0.isWhitespace }) {
            speak(text: String(token), language: language, slow: true)
        }
    }

    func stop() {
        synthesizer.stopSpeaking(at: .immediate)
        lock.lock()
        let callbacks = Array(pendingCompletions.values)
        pendingCompletions.removeAll()
        lock.unlock()
        callbacks.forEach { $0() }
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

        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("photos", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let destination = dir.appendingPathComponent("photo-\(UUID().uuidString).jpg")
        do {
            try data.write(to: destination, options: .atomic)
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
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1.0
        let renderer = UIGraphicsImageRenderer(size: CGSize(width: outputSide, height: outputSide), format: format)
        let cropped = renderer.image { _ in
            image.draw(
                in: CGRect(
                    x: -originX * scale,
                    y: -originY * scale,
                    width: image.size.width * scale,
                    height: image.size.height * scale
                )
            )
        }
        guard let data = cropped.jpegData(compressionQuality: 0.88) else { return nil }
        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("photos", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let destination = dir.appendingPathComponent("card-obj-\(UUID().uuidString).jpg")
        do {
            try data.write(to: destination, options: .atomic)
            return destination
        } catch {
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

/// Real iOS `AVAudioRecorder` + `AVAudioSession` voice capture into temporary cache directory
/// with live decibel metering and crash-free fallback on Simulator or denied mic permission.
@MainActor
final class IosAudioRecorderAdapter: NSObject, ObservableObject {
    @Published var availability: IosAudioAvailabilityState = .unavailable
    @Published var isRecording: Bool = false
    @Published var normalizedLevel: Float = 0

    private var recorder: AVAudioRecorder?
    private var meterTimer: Timer?
    private var recordingUrl: URL?
    private var startedAt: Date?
    private var peakLevel: Float = 0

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

            let dir = FileManager.default.temporaryDirectory
                .appendingPathComponent("audio_captures", isDirectory: true)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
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

        #if os(iOS)
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        #endif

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

struct IosPrivacyBlurResult {
    let payload: SquarePhotoPayload
    let facesDetected: Int
    let platesDetected: Int
    let totalRegionsBlurred: Int
    let usedDemoFallback: Bool
}

/// On-device Apple Vision (`VNDetectFaceRectanglesRequest` + lower-frame rectangular plate
/// heuristic) + CoreImage `CIPixellate` / `CIGaussianBlur` masking before Discover upload.
enum IosPrivacyBlurProcessor {
    private static let minSquareSidePx: CGFloat = 256
    private static let maxSquareSidePx: CGFloat = 1080

    static func prepareSquareMomentPhoto(
        sourceUriString: String?,
        fallbackCardId: String,
        applyPrivacyBlur: Bool = true
    ) async -> IosPrivacyBlurResult {
        #if canImport(UIKit) && canImport(CoreImage) && canImport(Vision)
        guard let sourceImage = loadLocalImage(uriString: sourceUriString) else {
            return demoFallback(cardId: fallbackCardId, applyPrivacyBlur: applyPrivacyBlur)
        }

        let squareImage = centerCropSquare(image: sourceImage)
        guard let cgImage = squareImage.cgImage else {
            return demoFallback(cardId: fallbackCardId, applyPrivacyBlur: applyPrivacyBlur)
        }

        let imgWidth = CGFloat(cgImage.width)
        let imgHeight = CGFloat(cgImage.height)
        var facesCount = 0
        var platesCount = 0
        var blurredRegions: [CGRect] = []
        var finalImage = squareImage

        if applyPrivacyBlur {
            let detected = detectSensitiveRegions(cgImage: cgImage, width: imgWidth, height: imgHeight)
            facesCount = detected.faces
            platesCount = detected.plates
            blurredRegions = detected.regions
            if !blurredRegions.isEmpty,
               let masked = applyCoreImageBlur(to: cgImage, regions: blurredRegions) {
                finalImage = masked
            }
        }

        guard let jpegData = finalImage.jpegData(compressionQuality: 0.82) else {
            return demoFallback(cardId: fallbackCardId, applyPrivacyBlur: applyPrivacyBlur)
        }

        let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("moments_photos", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let outUrl = dir.appendingPathComponent("moment-blur-\(UUID().uuidString).jpg")

        do {
            try jpegData.write(to: outUrl, options: .atomic)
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
                totalRegionsBlurred: blurredRegions.count,
                usedDemoFallback: false
            )
        } catch {
            return demoFallback(cardId: fallbackCardId, applyPrivacyBlur: applyPrivacyBlur)
        }
        #else
        return demoFallback(cardId: fallbackCardId, applyPrivacyBlur: applyPrivacyBlur)
        #endif
    }

    private static func demoFallback(cardId: String, applyPrivacyBlur: Bool) -> IosPrivacyBlurResult {
        let seed = Data("moment:\(cardId):\(applyPrivacyBlur)".utf8)
        let payload = SquarePhotoPayload(
            localUri: "demo://moments/square_\(cardId).webp",
            contentType: "image/webp",
            widthPx: 1080,
            heightPx: 1080,
            byteSize: 64_000,
            sha256: sha256Hex(data: seed),
            exifStripped: true,
            facePlateBlurApplied: applyPrivacyBlur,
            photoBytes: nil
        )
        return IosPrivacyBlurResult(
            payload: payload,
            facesDetected: 0,
            platesDetected: 0,
            totalRegionsBlurred: 0,
            usedDemoFallback: true
        )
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
    ) -> (faces: Int, plates: Int, regions: [CGRect]) {
        let faceRequest = VNDetectFaceRectanglesRequest()
        let plateRequest = VNDetectRectanglesRequest()
        plateRequest.minimumAspectRatio = 0.20
        plateRequest.maximumAspectRatio = 0.65
        plateRequest.minimumSize = 0.06
        plateRequest.maximumObservations = 6

        let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
        try? handler.perform([faceRequest, plateRequest])

        let imageBounds = CGRect(x: 0, y: 0, width: width, height: height)
        var regions: [CGRect] = []

        // Vision normalized coordinates have bottom-left origin, matching CoreImage coordinates directly!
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

    private static func applyCoreImageBlur(to cgImage: CGImage, regions: [CGRect]) -> UIImage? {
        let ciContext = CIContext(options: nil)
        let baseImage = CIImage(cgImage: cgImage)
        let extent = baseImage.extent
        var composited = baseImage

        for region in regions {
            let clipped = region.intersection(extent)
            guard !clipped.isNull, clipped.width > 2, clipped.height > 2 else { continue }
            let blockScale = max(12.0, min(28.0, min(clipped.width, clipped.height) / 5.0))

            let patch = baseImage
                .cropped(to: clipped)
                .clampedToExtent()
                .applyingFilter("CIPixellate", parameters: [kCIInputScaleKey: blockScale])
                .applyingFilter("CIGaussianBlur", parameters: [kCIInputRadiusKey: 4.0])
                .cropped(to: clipped)

            composited = patch.composited(over: composited)
        }

        guard let outCg = ciContext.createCGImage(composited, from: extent) else {
            return nil
        }
        return UIImage(cgImage: outCg, scale: 1.0, orientation: .up)
    }
    #endif
}

// MARK: - M7 Backend Endpoint Config, App Attestation & URLSession Transport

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

    static func isMomentsFeatureEnabled(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> Bool {
        if let raw = resolveConfigValue(key: "WORDWAY_ENABLE_MOMENTS", bundle: bundle, environment: environment) {
            return raw.lowercased() == "true" || raw == "1"
        }
        #if DEBUG
        return true
        #else
        return false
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

typealias IosAttestationProvider = IosDeviceCheckAttestationProvider

/// Native iOS `URLSession` transport implementing both KMP network seams:
/// - `IosCloudHttpBridge` -> `CloudHttpTransport` (`/api/cloud/v1` multipart + SSE streaming)
/// - `IosMomentsHttpBridge` -> `MomentsRawHttpClient` (`/api/moments/v1` JSON API)
final class IosHttpTransport: NSObject, IosCloudHttpBridge, IosMomentsHttpBridge {
    private let cloudOrigin: String
    private let attestationPlatform: String
    private let session: URLSession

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

        Task {
            defer { onComplete() }
            do {
                let (bytes, response) = try await session.bytes(for: urlRequest)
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
                completion(MomentsRawHttpResponseHttp(statusCode: Int32(httpResp.statusCode), body: body))
            } catch {
                completion(MomentsRawHttpResponseNetworkError(message: error.localizedDescription))
            }
        }
    }

    func uploadPresignedPhoto(
        uploadUrl: String,
        contentType: String,
        bytes: KotlinByteArray,
        completion: @escaping (MomentsRawHttpResponse) -> Void
    ) {
        guard let url = URL(string: uploadUrl) else {
            completion(MomentsRawHttpResponseNetworkError(message: "Invalid presigned upload URL"))
            return
        }
        var urlRequest = URLRequest(url: url)
        urlRequest.httpMethod = "PUT"
        urlRequest.timeoutInterval = 30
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
                completion(MomentsRawHttpResponseHttp(statusCode: Int32(httpResp.statusCode), body: body))
            } catch {
                completion(MomentsRawHttpResponseNetworkError(message: error.localizedDescription))
            }
        }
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

// MARK: - M8 Resumable HTTP Range ModelPack Downloader & Real Wi-Fi Detection

/// Real iOS Wi-Fi / wired Ethernet reachability monitor built on `Network.NWPathMonitor`
/// (PRD F-27/F-28, Ticket #65).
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

private final class RedirectPreservingRangeDelegate: NSObject, URLSessionTaskDelegate {
    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        guard let scheme = request.url?.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            completionHandler(nil)
            return
        }
        var redirected = request
        if let originalRange = task.originalRequest?.value(forHTTPHeaderField: "Range"),
           redirected.value(forHTTPHeaderField: "Range") == nil {
            redirected.setValue(originalRange, forHTTPHeaderField: "Range")
        }
        if redirected.value(forHTTPHeaderField: "Accept-Encoding") == nil {
            redirected.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        }
        completionHandler(redirected)
    }
}

/// Real resumable HTTP Range ModelPack downloader for iOS storing artifacts in
/// `Application Support/model_packs/<localFileName>` with `.part` resume, `CryptoKit.SHA256`
/// verification, atomic file replacement, disk reconciliation, and off-`@MainActor` streaming/disk I/O.
final class IosModelPackDownloader: ObservableObject {
    @MainActor @Published var metricsByPackId: [String: ModelPackDownloadSnapshot] = [:]
    @MainActor @Published var allowCellularDownload: Bool = false

    let mirrorBaseUrl: String
    private let storageDir: URL
    private let connectivityChecker: IosConnectivityChecker
    private let session: URLSession
    private let ownsSession: Bool
    private let redirectDelegate = RedirectPreservingRangeDelegate()
    private let stateLock = NSLock()
    private var activeTasks: [String: (token: UUID, task: Task<Void, Never>)] = [:]
    private var transferTokens: [String: UUID] = [:]
    private var pausedPacks: Set<String> = []
    private var removedPacks: Set<String> = []
    private var shuttingDown: Bool = false
    private var sessionInvalidated: Bool = false

    private static let streamBufferBytes = 64 * 1024
    private static let progressEmitIntervalSeconds: TimeInterval = 0.35

    init(
        mirrorBaseUrl: String = "",
        storageDir: URL? = nil,
        connectivityChecker: IosConnectivityChecker = IosConnectivityChecker(),
        session: URLSession? = nil
    ) {
        self.mirrorBaseUrl = mirrorBaseUrl
        if let customDir = storageDir {
            self.storageDir = customDir
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.storageDir = appSupport.appendingPathComponent("model_packs", isDirectory: true)
        }
        self.connectivityChecker = connectivityChecker
        if let customSession = session {
            self.session = customSession
            self.ownsSession = false
        } else {
            let config = URLSessionConfiguration.default
            config.requestCachePolicy = .reloadIgnoringLocalCacheData
            config.timeoutIntervalForRequest = 30
            config.timeoutIntervalForResource = 60 * 60
            self.session = URLSession(configuration: config, delegate: redirectDelegate, delegateQueue: nil)
            self.ownsSession = true
        }
    }

    deinit {
        cancelAll()
    }

    var isOnWifi: Bool {
        connectivityChecker.isOnWifi
    }

    func installedModelUrl(descriptor: ModelPackDescriptor) -> URL? {
        let target = storageDir.appendingPathComponent(descriptor.localFileName)
        guard FileManager.default.fileExists(atPath: target.path),
              let attrs = try? FileManager.default.attributesOfItem(atPath: target.path),
              let fileSize = (attrs[.size] as? NSNumber)?.int64Value,
              fileSize > 0 else {
            return nil
        }
        return target
    }

    func installedModelFile(descriptor: ModelPackDescriptor) -> URL? {
        installedModelUrl(descriptor: descriptor)
    }

    func partFileUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent("\(descriptor.localFileName).part")
    }

    func scanDiskState(descriptors: [ModelPackDescriptor]) -> (installedIds: Set<String>, partialBytes: [String: KotlinLong]) {
        var installedIds = Set<String>()
        var partialBytes: [String: KotlinLong] = [:]
        for descriptor in descriptors {
            if installedModelUrl(descriptor: descriptor) != nil {
                installedIds.insert(descriptor.id)
            } else {
                let part = partFileUrl(descriptor: descriptor)
                let size = fileSizeBytes(at: part)
                if size > 0 {
                    partialBytes[descriptor.id] = KotlinLong(value: size)
                }
            }
        }
        return (installedIds: installedIds, partialBytes: partialBytes)
    }

    @MainActor
    func startOrResume(
        descriptor: ModelPackDescriptor,
        modelPacks: ModelPacksModule,
        freeStorageBytes: Int64
    ) {
        let packId = descriptor.id
        if hasActiveTransfer(for: packId) {
            return
        }

        guard let resolvedUrlString = descriptor.resolveDownloadUrl(mirrorBaseUrl: mirrorBaseUrl),
              let resolvedUrl = URL(string: resolvedUrlString),
              let scheme = resolvedUrl.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            let notice = descriptor.customMirrorNoticeVi
                ?? "Gói model này cần máy chủ mirror nội bộ để tải về."
            _ = modelPacks.failDownload(packId: packId, reason: notice)
            metricsByPackId[packId] = ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: 0,
                totalBytes: descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: notice
            )
            return
        }

        let policy = NetworkPolicy(
            isOnWifi: connectivityChecker.isOnWifi,
            allowCellularDownload: allowCellularDownload
        )
        let startOutcome = modelPacks.startDownload(
            packId: packId,
            freeStorageBytes: freeStorageBytes,
            networkPolicy: policy
        )

        switch onEnum(of: startOutcome) {
        case .failed(let failed):
            metricsByPackId[packId] = ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: fileSizeBytes(at: partFileUrl(descriptor: descriptor)),
                totalBytes: descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: failed.messageVi
            )
            return
        case .succeeded(let succeeded):
            if succeeded.pack.status == ModelPackStatus.installed,
               installedModelUrl(descriptor: descriptor) != nil {
                metricsByPackId.removeValue(forKey: packId)
                return
            }
        }

        let transferToken = UUID()
        stateLock.lock()
        let priorTask = activeTasks[packId]?.task
        pausedPacks.remove(packId)
        removedPacks.remove(packId)
        shuttingDown = false
        transferTokens[packId] = transferToken

        let task = Task.detached(priority: .utility) { [weak self] in
            if let priorTask {
                priorTask.cancel()
                _ = await priorTask.value
            }
            guard let self else { return }
            defer {
                self.finishActiveTask(for: packId, token: transferToken)
            }
            guard self.isCurrentToken(transferToken, for: packId) else { return }
            await self.executeTransfer(
                descriptor: descriptor,
                url: resolvedUrl,
                transferToken: transferToken,
                modelPacks: modelPacks
            )
        }
        activeTasks[packId] = (token: transferToken, task: task)
        stateLock.unlock()

        priorTask?.cancel()
    }

    @MainActor
    func pause(packId: String, modelPacks: ModelPacksModule) {
        stateLock.lock()
        pausedPacks.insert(packId)
        let running = activeTasks[packId]?.task
        stateLock.unlock()

        if let running {
            running.cancel()
        } else {
            _ = modelPacks.pauseDownload(packId: packId)
            if let prev = metricsByPackId[packId] {
                metricsByPackId[packId] = ModelPackDownloadSnapshot(
                    packId: prev.packId,
                    downloadedBytes: prev.downloadedBytes,
                    totalBytes: prev.totalBytes,
                    bytesPerSecond: 0,
                    isVerifying: false,
                    errorMessage: nil
                )
            }
        }
    }

    @MainActor
    func removePack(descriptor: ModelPackDescriptor, modelPacks: ModelPacksModule) {
        let packId = descriptor.id
        let cleanupToken = UUID()

        stateLock.lock()
        removedPacks.insert(packId)
        pausedPacks.remove(packId)
        transferTokens.removeValue(forKey: packId)
        let priorTask = activeTasks[packId]?.task
        let cleanupTask = Task.detached(priority: .utility) { [weak self] in
            if let priorTask {
                priorTask.cancel()
                _ = await priorTask.value
            }
            guard let self else { return }
            defer {
                self.finishActiveTask(for: packId, token: cleanupToken)
            }
            self.deletePackFiles(descriptor: descriptor)
        }
        activeTasks[packId] = (token: cleanupToken, task: cleanupTask)
        stateLock.unlock()

        priorTask?.cancel()
        metricsByPackId.removeValue(forKey: packId)
        switch onEnum(of: modelPacks.removePack(packId: packId)) {
        case .removed:
            break
        case .failed(let failed):
            metricsByPackId[packId] = ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: 0,
                totalBytes: descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: failed.messageVi
            )
        }
    }

    func cancelAll() {
        stateLock.lock()
        shuttingDown = true
        let tasks = activeTasks.values.map(\.task)
        activeTasks.removeAll()
        transferTokens.removeAll()
        let shouldInvalidate = ownsSession && !sessionInvalidated
        if shouldInvalidate {
            sessionInvalidated = true
        }
        stateLock.unlock()

        for task in tasks {
            task.cancel()
        }
        if shouldInvalidate {
            session.invalidateAndCancel()
        }
    }

    private func executeTransfer(
        descriptor: ModelPackDescriptor,
        url: URL,
        transferToken: UUID,
        modelPacks: ModelPacksModule
    ) async {
        let packId = descriptor.id
        try? FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        let partUrl = partFileUrl(descriptor: descriptor)
        var initialOffset = fileSizeBytes(at: partUrl)
        if descriptor.sizeBytes > 0 && initialOffset > descriptor.sizeBytes {
            try? FileManager.default.removeItem(at: partUrl)
            initialOffset = 0
        }

        await setMetricsIfCurrent(
            packId: packId,
            transferToken: transferToken,
            snapshot: ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: initialOffset,
                totalBytes: descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: nil
            )
        )

        var downloaded = initialOffset
        var effectiveTotal = descriptor.sizeBytes

        do {
            let alreadyCompleteOnDisk = descriptor.sizeBytes > 0 && initialOffset == descriptor.sizeBytes
            if !alreadyCompleteOnDisk {
                var request = URLRequest(url: url)
                request.httpMethod = "GET"
                request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
                request.setValue("Wordway/1.0.0", forHTTPHeaderField: "User-Agent")
                if initialOffset > 0 {
                    request.setValue("bytes=\(initialOffset)-", forHTTPHeaderField: "Range")
                }

                let (asyncBytes, response) = try await session.bytes(for: request, delegate: redirectDelegate)
                guard let httpResponse = response as? HTTPURLResponse else {
                    throw URLError(.badServerResponse)
                }

                let statusCode = httpResponse.statusCode
                let writeOffset: Int64
                switch statusCode {
                case 206:
                    let rangeHeader = httpResponse.value(forHTTPHeaderField: "Content-Range")
                    let parsed = Self.parseContentRange(rangeHeader)
                    if let parsed {
                        if parsed.start == initialOffset {
                            writeOffset = initialOffset
                        } else if parsed.start == 0 {
                            writeOffset = 0
                        } else {
                            throw URLError(.badServerResponse)
                        }
                        if let total = parsed.total, total > 0 {
                            effectiveTotal = total
                        }
                    } else {
                        writeOffset = initialOffset
                        let expectedLen = httpResponse.expectedContentLength
                        if expectedLen > 0 {
                            effectiveTotal = writeOffset + expectedLen
                        }
                    }
                case 200:
                    writeOffset = 0
                    let expectedLen = httpResponse.expectedContentLength
                    if expectedLen > 0 {
                        effectiveTotal = expectedLen
                    }
                case 416:
                    if initialOffset > 0 && initialOffset == descriptor.sizeBytes {
                        writeOffset = initialOffset
                    } else {
                        try? FileManager.default.removeItem(at: partUrl)
                        throw URLError(.dataLengthExceedsMaximum)
                    }
                default:
                    let msg = "Máy chủ tạm thời không phản hồi (mã \(statusCode)). Nhấn thử lại."
                    await recordFailure(
                        descriptor: descriptor,
                        partUrl: partUrl,
                        reason: msg,
                        transferToken: transferToken,
                        modelPacks: modelPacks
                    )
                    return
                }

                if statusCode != 416 {
                    if !FileManager.default.fileExists(atPath: partUrl.path) {
                        FileManager.default.createFile(atPath: partUrl.path, contents: nil)
                    }
                    let handle = try FileHandle(forWritingTo: partUrl)
                    defer {
                        // Sync once at completion, pause, or abort — never per chunk.
                        try? handle.synchronize()
                        try? handle.close()
                    }
                    try handle.truncate(atOffset: UInt64(max(0, writeOffset)))
                    try handle.seek(toOffset: UInt64(max(0, writeOffset)))

                    downloaded = writeOffset
                    var chunkBuffer = [UInt8]()
                    chunkBuffer.reserveCapacity(Self.streamBufferBytes)
                    var windowStart = Date()
                    var windowBytes: Int64 = 0
                    var smoothedBps: Int64 = 0
                    var lastEmit = Date()

                    for try await byte in asyncBytes {
                        if Task.isCancelled || !isActiveTransfer(transferToken, for: packId) {
                            break
                        }
                        chunkBuffer.append(byte)
                        if chunkBuffer.count >= Self.streamBufferBytes {
                            try chunkBuffer.withUnsafeBufferPointer { ptr in
                                try handle.write(contentsOf: UnsafeRawBufferPointer(ptr))
                            }
                            let written = Int64(chunkBuffer.count)
                            downloaded += written
                            windowBytes += written
                            chunkBuffer.removeAll(keepingCapacity: true)

                            let now = Date()
                            if now.timeIntervalSince(lastEmit) >= Self.progressEmitIntervalSeconds {
                                let elapsed = max(0.001, now.timeIntervalSince(windowStart))
                                let instantBps = Int64(Double(windowBytes) / elapsed)
                                smoothedBps = smoothedBps == 0 ? instantBps : (smoothedBps * 6 + instantBps * 4) / 10
                                let progressDownloaded = downloaded
                                let progressTotal = effectiveTotal
                                let progressBps = smoothedBps
                                await MainActor.run {
                                    guard self.isActiveTransfer(transferToken, for: packId) else { return }
                                    self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                                        packId: packId,
                                        downloadedBytes: progressDownloaded,
                                        totalBytes: progressTotal,
                                        bytesPerSecond: progressBps,
                                        isVerifying: false,
                                        errorMessage: nil
                                    )
                                    let clamped = min(descriptor.sizeBytes, max(0, progressDownloaded))
                                    _ = modelPacks.updateDownloadProgress(packId: packId, downloadedBytes: clamped)
                                }
                                windowStart = now
                                windowBytes = 0
                                lastEmit = now
                            }
                        }
                    }

                    if !chunkBuffer.isEmpty {
                        try chunkBuffer.withUnsafeBufferPointer { ptr in
                            try handle.write(contentsOf: UnsafeRawBufferPointer(ptr))
                        }
                        downloaded += Int64(chunkBuffer.count)
                        chunkBuffer.removeAll()
                    }
                }
            }

            if !isCurrentToken(transferToken, for: packId) {
                if isRemoved(packId) {
                    deletePackFiles(descriptor: descriptor)
                }
                return
            }
            if isPaused(packId) || Task.isCancelled {
                await recordPause(
                    descriptor: descriptor,
                    partUrl: partUrl,
                    totalBytes: effectiveTotal,
                    transferToken: transferToken,
                    modelPacks: modelPacks
                )
                return
            }
            if effectiveTotal > 0 && downloaded < effectiveTotal {
                throw URLError(.networkConnectionLost)
            }

            let finalDownloaded = downloaded
            let finalTotal = effectiveTotal
            await MainActor.run {
                guard self.isActiveTransfer(transferToken, for: packId) else { return }
                let finalClamped = min(descriptor.sizeBytes, max(0, finalDownloaded))
                _ = modelPacks.updateDownloadProgress(packId: packId, downloadedBytes: finalClamped)
                self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                    packId: packId,
                    downloadedBytes: finalDownloaded,
                    totalBytes: finalTotal,
                    bytesPerSecond: 0,
                    isVerifying: true,
                    errorMessage: nil
                )
            }

            let actualSha = try Self.computeFileSha256Hex(at: partUrl)

            if !isCurrentToken(transferToken, for: packId) {
                if isRemoved(packId) {
                    deletePackFiles(descriptor: descriptor)
                }
                return
            }
            if isPaused(packId) || Task.isCancelled {
                await recordPause(
                    descriptor: descriptor,
                    partUrl: partUrl,
                    totalBytes: effectiveTotal,
                    transferToken: transferToken,
                    modelPacks: modelPacks
                )
                return
            }

            let expectedSha = descriptor.checksumSha256.trimmingCharacters(in: .whitespacesAndNewlines)
            if actualSha.caseInsensitiveCompare(expectedSha) == .orderedSame {
                let finalUrl = storageDir.appendingPathComponent(descriptor.localFileName)
                guard isActiveTransfer(transferToken, for: packId) else {
                    if isRemoved(packId) {
                        deletePackFiles(descriptor: descriptor)
                    }
                    return
                }
                try Self.atomicReplaceItem(from: partUrl, to: finalUrl)

                let installed = await MainActor.run { () -> Bool in
                    guard self.isActiveTransfer(transferToken, for: packId) else {
                        return false
                    }
                    switch onEnum(of: modelPacks.completeDownload(packId: packId, actualChecksumSha256: actualSha)) {
                    case .succeeded:
                        self.metricsByPackId.removeValue(forKey: packId)
                        return true
                    case .failed(let failed):
                        self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                            packId: packId,
                            downloadedBytes: 0,
                            totalBytes: descriptor.sizeBytes,
                            bytesPerSecond: 0,
                            isVerifying: false,
                            errorMessage: failed.messageVi
                        )
                        return false
                    }
                }
                if !installed && isRemoved(packId) {
                    deletePackFiles(descriptor: descriptor)
                }
            } else {
                try? FileManager.default.removeItem(at: partUrl)
                let mismatchMsg = "Tệp tải về chưa toàn vẹn. Nhấn thử lại để tải lại gói."
                await MainActor.run {
                    guard self.isCurrentToken(transferToken, for: packId), !self.isShuttingDown() else { return }
                    _ = modelPacks.updateDownloadProgress(packId: packId, downloadedBytes: 0)
                    _ = modelPacks.failDownload(packId: packId, reason: mismatchMsg)
                    self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                        packId: packId,
                        downloadedBytes: 0,
                        totalBytes: descriptor.sizeBytes,
                        bytesPerSecond: 0,
                        isVerifying: false,
                        errorMessage: mismatchMsg
                    )
                }
            }
        } catch is CancellationError {
            await handleStopOrRemoval(
                descriptor: descriptor,
                partUrl: partUrl,
                totalBytes: effectiveTotal,
                transferToken: transferToken,
                modelPacks: modelPacks
            )
        } catch {
            if isShuttingDown() || !isCurrentToken(transferToken, for: packId) || isPaused(packId) || Task.isCancelled {
                await handleStopOrRemoval(
                    descriptor: descriptor,
                    partUrl: partUrl,
                    totalBytes: effectiveTotal,
                    transferToken: transferToken,
                    modelPacks: modelPacks
                )
            } else {
                let reason = "Mất kết nối khi tải. Nhấn tiếp tục tải khi có mạng ổn định."
                await recordFailure(
                    descriptor: descriptor,
                    partUrl: partUrl,
                    reason: reason,
                    transferToken: transferToken,
                    modelPacks: modelPacks
                )
            }
        }
    }

    private func handleStopOrRemoval(
        descriptor: ModelPackDescriptor,
        partUrl: URL,
        totalBytes: Int64,
        transferToken: UUID,
        modelPacks: ModelPacksModule
    ) async {
        if isShuttingDown() { return }
        let packId = descriptor.id
        if !isCurrentToken(transferToken, for: packId) {
            if isRemoved(packId) {
                deletePackFiles(descriptor: descriptor)
            }
            return
        }
        if isPaused(packId) {
            await recordPause(
                descriptor: descriptor,
                partUrl: partUrl,
                totalBytes: totalBytes,
                transferToken: transferToken,
                modelPacks: modelPacks
            )
        }
    }

    private func recordPause(
        descriptor: ModelPackDescriptor,
        partUrl: URL,
        totalBytes: Int64,
        transferToken: UUID,
        modelPacks: ModelPacksModule
    ) async {
        let packId = descriptor.id
        guard !isShuttingDown(), isCurrentToken(transferToken, for: packId) else { return }
        let savedBytes = min(descriptor.sizeBytes, max(0, fileSizeBytes(at: partUrl)))
        await MainActor.run {
            guard !self.isShuttingDown(), self.isCurrentToken(transferToken, for: packId) else { return }
            _ = modelPacks.updateDownloadProgress(packId: packId, downloadedBytes: savedBytes)
            _ = modelPacks.pauseDownload(packId: packId)
            self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: savedBytes,
                totalBytes: totalBytes > 0 ? totalBytes : descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: nil
            )
        }
    }

    private func recordFailure(
        descriptor: ModelPackDescriptor,
        partUrl: URL,
        reason: String,
        transferToken: UUID,
        modelPacks: ModelPacksModule
    ) async {
        let packId = descriptor.id
        guard !isShuttingDown(), isCurrentToken(transferToken, for: packId) else { return }
        let savedBytes = min(descriptor.sizeBytes, max(0, fileSizeBytes(at: partUrl)))
        await MainActor.run {
            guard !self.isShuttingDown(), self.isCurrentToken(transferToken, for: packId) else { return }
            if savedBytes > 0 {
                _ = modelPacks.updateDownloadProgress(packId: packId, downloadedBytes: savedBytes)
            }
            _ = modelPacks.failDownload(packId: packId, reason: reason)
            self.metricsByPackId[packId] = ModelPackDownloadSnapshot(
                packId: packId,
                downloadedBytes: savedBytes,
                totalBytes: descriptor.sizeBytes,
                bytesPerSecond: 0,
                isVerifying: false,
                errorMessage: reason
            )
        }
    }

    private func setMetricsIfCurrent(
        packId: String,
        transferToken: UUID,
        snapshot: ModelPackDownloadSnapshot
    ) async {
        await MainActor.run {
            guard !self.isShuttingDown(), self.isCurrentToken(transferToken, for: packId) else { return }
            self.metricsByPackId[packId] = snapshot
        }
    }

    private func deletePackFiles(descriptor: ModelPackDescriptor) {
        let finalUrl = storageDir.appendingPathComponent(descriptor.localFileName)
        let partUrl = partFileUrl(descriptor: descriptor)
        try? FileManager.default.removeItem(at: finalUrl)
        try? FileManager.default.removeItem(at: partUrl)
    }

    private func fileSizeBytes(at url: URL) -> Int64 {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.int64Value else {
            return 0
        }
        return max(0, size)
    }

    private func hasActiveTransfer(for packId: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return activeTasks[packId] != nil &&
            transferTokens[packId] != nil &&
            !pausedPacks.contains(packId) &&
            !removedPacks.contains(packId)
    }

    private func isCurrentToken(_ token: UUID, for packId: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return transferTokens[packId] == token && !removedPacks.contains(packId)
    }

    private func isActiveTransfer(_ token: UUID, for packId: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return transferTokens[packId] == token &&
            !pausedPacks.contains(packId) &&
            !removedPacks.contains(packId) &&
            !shuttingDown
    }

    private func isPaused(_ packId: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return pausedPacks.contains(packId)
    }

    private func isRemoved(_ packId: String) -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return removedPacks.contains(packId)
    }

    private func isShuttingDown() -> Bool {
        stateLock.lock()
        defer { stateLock.unlock() }
        return shuttingDown
    }

    private func finishActiveTask(for packId: String, token: UUID) {
        stateLock.lock()
        if activeTasks[packId]?.token == token {
            activeTasks.removeValue(forKey: packId)
        }
        stateLock.unlock()
    }

    private static func atomicReplaceItem(from partUrl: URL, to finalUrl: URL) throws {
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
    }

    private static func computeFileSha256Hex(at url: URL) throws -> String {
        #if canImport(CryptoKit)
        let handle = try FileHandle(forReadingFrom: url)
        defer { try? handle.close() }
        var hasher = SHA256()
        while true {
            let chunk = try handle.read(upToCount: streamBufferBytes) ?? Data()
            if chunk.isEmpty { break }
            hasher.update(data: chunk)
        }
        let digest = hasher.finalize()
        return digest.map { String(format: "%02x", $0) }.joined()
        #else
        return ""
        #endif
    }

    private static func parseContentRange(_ header: String?) -> (start: Int64, total: Int64?)? {
        guard let raw = header?.trimmingCharacters(in: .whitespacesAndNewlines),
              raw.lowercased().hasPrefix("bytes ") else {
            return nil
        }
        let spec = String(raw.dropFirst(6)).trimmingCharacters(in: .whitespaces)
        let slashParts = spec.split(separator: "/", maxSplits: 1)
        guard slashParts.count == 2 else { return nil }
        let dashParts = slashParts[0].split(separator: "-", maxSplits: 1)
        guard let start = Int64(dashParts[0].trimmingCharacters(in: .whitespaces)) else { return nil }
        let totalStr = String(slashParts[1]).trimmingCharacters(in: .whitespaces)
        let total = totalStr == "*" ? nil : Int64(totalStr)
        return (start: start, total: total)
    }
}

// MARK: - M8 Symmetric iOS LiteRT-LM On-Device Gemma 4 Inference Bridge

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

/// Native iOS on-device `SFSpeechRecognizer` dictation bridge (ADR-0007).
/// Emits live partial transcripts and ~1.5s silence auto-stop, and signals automatic
/// fallback to `IosAudioRecorderAdapter` + Gemma 4 multimodal audio when offline ASR is unavailable.
@MainActor
final class IosSpeechRecognizerAdapter: NSObject, ObservableObject {
    @Published var isListening: Bool = false
    @Published var partialTranscript: String = ""
    @Published var normalizedRmsLevel: Float = 0
    @Published var isOnDeviceAvailable: Bool = false

    #if canImport(Speech) && os(iOS)
    private let audioEngine = AVAudioEngine()
    private var recognitionRequest: SFSpeechAudioBufferRecognitionRequest?
    private var recognitionTask: SFSpeechRecognitionTask?
    #endif
    private var silenceTimer: Timer?
    private var activeCallback: ((IosSpeechDictationResult) -> Void)?
    private var completedSession: Bool = false

    override init() {
        super.init()
        refreshAvailability()
    }

    func refreshAvailability(localeIdentifier: String = "vi-VN") {
        #if canImport(Speech) && os(iOS) && !targetEnvironment(simulator)
        if let recognizer = SFSpeechRecognizer(locale: Locale(identifier: localeIdentifier)) {
            isOnDeviceAvailable = recognizer.isAvailable && recognizer.supportsOnDeviceRecognition
        } else {
            isOnDeviceAvailable = false
        }
        #else
        isOnDeviceAvailable = false
        #endif
    }

    func startListening(
        localeIdentifier: String = "vi-VN",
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
                    self?.normalizedRmsLevel = level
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
        stopInternal()
        callback?(result)
    }

    private func stopInternal() {
        silenceTimer?.invalidate()
        silenceTimer = nil
        #if canImport(Speech) && os(iOS)
        if audioEngine.isRunning {
            audioEngine.stop()
            audioEngine.inputNode.removeTap(onBus: 0)
        }
        recognitionRequest?.endAudio()
        recognitionRequest = nil
        recognitionTask?.cancel()
        recognitionTask = nil
        #endif
        isListening = false
        normalizedRmsLevel = 0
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

/// Symmetric iOS on-device inference adapter implementing `IosOnDeviceInferenceBridge`.
///
/// - Checks whether `core-offline-v1` (`gemma-4-E2B-it.litertlm`) exists on disk via
///   `IosModelPackDownloader.installedModelFile(descriptor:)`.
/// - Delegates prompt construction and canonical contract-validated JSON parsing to shared KMP
///   `LiteRtBilingualPromptCodec`.
/// - Exposes an injectable `LiteRtSwiftEngineHandler` hook (plus `#if canImport(LiteRTLM)` ready
///   path for physical iOS builds) and falls back cleanly to `DemoOnDeviceInferencePort` when
///   unpacked, on Simulator, or if native initialization fails.
final class IosLiteRtInferenceAdapter: NSObject, IosOnDeviceInferenceBridge {
    static let defaultModelVersion = LiteRtBilingualPromptCodec.shared.DEFAULT_MODEL_VERSION

    private let modelFileProvider: () -> URL?
    private let engineHandler: LiteRtSwiftEngineHandler?
    private let streamingEngineHandler: LiteRtSwiftStreamingEngineHandler?
    private let modelVersion: String
    private let lock = NSLock()
    private var activeTasks: [String: (token: UUID, task: Task<Void, Never>)] = [:]
    private var cancelledAskIds: Set<String> = []

    init(
        modelFileProvider: @escaping () -> URL?,
        engineHandler: LiteRtSwiftEngineHandler? = nil,
        streamingEngineHandler: LiteRtSwiftStreamingEngineHandler? = nil,
        modelVersion: String = IosLiteRtInferenceAdapter.defaultModelVersion
    ) {
        self.modelFileProvider = modelFileProvider
        self.engineHandler = engineHandler
        self.streamingEngineHandler = streamingEngineHandler
        self.modelVersion = modelVersion
        super.init()
    }

    convenience init(
        modelPackDownloader: IosModelPackDownloader,
        engineHandler: LiteRtSwiftEngineHandler? = nil,
        streamingEngineHandler: LiteRtSwiftStreamingEngineHandler? = nil,
        modelVersion: String = IosLiteRtInferenceAdapter.defaultModelVersion
    ) {
        self.init(
            modelFileProvider: {
                guard let descriptor = ModelPackCatalog.shared.descriptorFor(
                    packId: ModelPackCatalog.shared.CORE_OFFLINE_PACK_ID
                ) else {
                    return nil
                }
                return modelPackDownloader.installedModelFile(descriptor: descriptor)
            },
            engineHandler: engineHandler,
            streamingEngineHandler: streamingEngineHandler,
            modelVersion: modelVersion
        )
    }

    func streamInference(
        input: OnDeviceInferenceInput,
        onEvent: @escaping (EngineAskEvent) -> Void,
        onFallbackToDemo: @escaping () -> Void,
        onComplete: @escaping () -> Void
    ) {
        let req = input.request
        let askId = req.askId

        guard let modelUrl = modelFileProvider(),
              FileManager.default.isReadableFile(atPath: modelUrl.path) else {
            if consumePreCancellation(askId) {
                emitCancelled(askId: askId, idempotencyKey: req.idempotencyKey, onEvent: onEvent, onComplete: onComplete)
                return
            }
            onFallbackToDemo()
            return
        }

        guard let activeStreamHandler = resolveStreamingEngineHandler() else {
            if consumePreCancellation(askId) {
                emitCancelled(askId: askId, idempotencyKey: req.idempotencyKey, onEvent: onEvent, onComplete: onComplete)
                return
            }
            onFallbackToDemo()
            return
        }

        let prompt = LiteRtBilingualPromptCodec.shared.buildStreamingAskPrompt(input: input)
        let targetVersion = modelVersion
        let taskToken = UUID()

        // Atomically check pre-cancellation AND register activeTasks[askId] BEFORE releasing `lock`
        // so fast task completions cannot execute `defer` cleanup ahead of registration.
        lock.lock()
        if cancelledAskIds.remove(askId) != nil {
            lock.unlock()
            emitCancelled(askId: askId, idempotencyKey: req.idempotencyKey, onEvent: onEvent, onComplete: onComplete)
            return
        }

        let task = Task.detached(priority: .userInitiated) { [weak self] in
            guard let self else {
                onComplete()
                return
            }
            defer {
                self.finishTask(for: askId, token: taskToken)
            }

            if Task.isCancelled || self.isCancelled(askId) {
                self.emitCancelled(
                    askId: askId,
                    idempotencyKey: req.idempotencyKey,
                    onEvent: onEvent,
                    onComplete: onComplete
                )
                return
            }

            let photoData = Self.loadPhotoDataIfApplicable(input: input)
            let audioData = Self.loadAudioFallbackDataIfApplicable(input: input)
            let parser = LiteRtBilingualPromptCodec.shared.createStreamParser(
                request: req,
                modelVersion: targetVersion
            )
            let parserLock = NSLock()
            var streamedAnyChunk = false

            do {
                let rawOutput = try await activeStreamHandler(modelUrl, prompt, photoData, audioData, askId) { chunk in
                    guard !chunk.isEmpty, !self.isCancelled(askId) else { return }
                    parserLock.lock()
                    streamedAnyChunk = true
                    let liveEvents = parser.pushChunk(chunk: chunk)
                    parserLock.unlock()
                    for ev in liveEvents {
                        onEvent(ev)
                    }
                }
                if Task.isCancelled || self.isCancelled(askId) {
                    self.emitCancelled(
                        askId: askId,
                        idempotencyKey: req.idempotencyKey,
                        onEvent: onEvent,
                        onComplete: onComplete
                    )
                    return
                }

                parserLock.lock()
                var finalEvents: [EngineAskEvent] = []
                if !streamedAnyChunk && !rawOutput.isEmpty {
                    finalEvents.append(contentsOf: parser.pushChunk(chunk: rawOutput))
                }
                finalEvents.append(contentsOf: parser.finish())
                parserLock.unlock()

                for ev in finalEvents {
                    if Task.isCancelled || self.isCancelled(askId) {
                        self.emitCancelled(
                            askId: askId,
                            idempotencyKey: req.idempotencyKey,
                            onEvent: onEvent,
                            onComplete: onComplete
                        )
                        return
                    }
                    onEvent(ev)
                }
                onComplete()
            } catch is CancellationError {
                self.emitCancelled(
                    askId: askId,
                    idempotencyKey: req.idempotencyKey,
                    onEvent: onEvent,
                    onComplete: onComplete
                )
            } catch {
                if self.isCancelled(askId) {
                    self.emitCancelled(
                        askId: askId,
                        idempotencyKey: req.idempotencyKey,
                        onEvent: onEvent,
                        onComplete: onComplete
                    )
                } else {
                    onFallbackToDemo()
                }
            }
        }
        activeTasks[askId] = (token: taskToken, task: task)
        lock.unlock()
    }

    func cancel(askId: String) {
        lock.lock()
        cancelledAskIds.insert(askId)
        let running = activeTasks.removeValue(forKey: askId)?.task
        lock.unlock()
        running?.cancel()
    }

    func close() {
        lock.lock()
        let tasks = activeTasks.values.map(\.task)
        activeTasks.removeAll()
        cancelledAskIds.removeAll()
        lock.unlock()
        for task in tasks {
            task.cancel()
        }
    }

    private func emitCancelled(
        askId: String,
        idempotencyKey: String,
        onEvent: @escaping (EngineAskEvent) -> Void,
        onComplete: @escaping () -> Void
    ) {
        onEvent(
            EngineAskEventFailed(
                askId: askId,
                idempotencyKey: idempotencyKey,
                failure: EngineFailureCancelled(message: "Engine request cancelled")
            )
        )
        onComplete()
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

    func runBenchmark(packId: String) async -> OfflineBenchmarkMetrics? {
        guard let modelUrl = modelFileProvider(),
              FileManager.default.isReadableFile(atPath: modelUrl.path),
              let activeHandler = resolveEngineHandler() else {
            return nil
        }
        let start = Date()
        do {
            let output = try await activeHandler(
                modelUrl,
                "Translate 'cốc cà phê' into English in one short sentence.",
                nil,
                nil,
                "benchmark-\(packId)"
            )
            let elapsedMs = max(1, Int64(Date().timeIntervalSince(start) * 1000))
            let elapsedSec = max(0.05, Double(elapsedMs) / 1000.0)
            let estTokens = max(4.0, Double(output.count) / 4.0)
            let ramMb = Int32(ProcessInfo.processInfo.physicalMemory / (1024 * 1024 * 4))
            return OfflineBenchmarkMetrics(
                packId: packId,
                initTimeMs: elapsedMs / 3,
                ttftMs: elapsedMs,
                prefillTokensPerSec: 16.0 / elapsedSec,
                decodeTokensPerSec: estTokens / elapsedSec,
                ramUsedMb: max(256, ramMb),
                recordedAtUtcMs: Int64(Date().timeIntervalSince1970 * 1000)
            )
        } catch {
            return nil
        }
    }

    private static func loadAudioFallbackDataIfApplicable(input: OnDeviceInferenceInput) -> Data? {
        if let q = input.request.questionText?.trimmingCharacters(in: .whitespacesAndNewlines), !q.isEmpty {
            return nil
        }
        guard let rawUri = input.request.audioUri?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawUri.isEmpty,
              !rawUri.lowercased().hasPrefix("demo://") else {
            return nil
        }
        if let url = URL(string: rawUri), url.isFileURL {
            return try? Data(contentsOf: url)
        }
        if FileManager.default.fileExists(atPath: rawUri) {
            return try? Data(contentsOf: URL(fileURLWithPath: rawUri))
        }
        return nil
    }

    private static func loadPhotoDataIfApplicable(input: OnDeviceInferenceInput) -> Data? {
        if let scenarioId = input.request.scenarioId,
           !scenarioId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return nil
        }
        guard let rawUri = input.effectivePhotoUri?.trimmingCharacters(in: .whitespacesAndNewlines),
              !rawUri.isEmpty,
              !rawUri.lowercased().hasPrefix("demo://") else {
            return nil
        }
        let rawData: Data?
        if let url = URL(string: rawUri), url.isFileURL {
            rawData = try? Data(contentsOf: url)
        } else if FileManager.default.fileExists(atPath: rawUri) {
            rawData = try? Data(contentsOf: URL(fileURLWithPath: rawUri))
        } else {
            rawData = nil
        }
        guard let data = rawData, !data.isEmpty else {
            return nil
        }
        return normalizeImageDataForLiteRt(data, maxLongEdge: input.request.batterySaver ? 384 : 448)
    }

    private static func isSupportedLiteRtImageData(_ data: Data) -> Bool {
        let bytes = [UInt8](data.prefix(8))
        if bytes.count >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
            return true
        }
        if bytes.count >= 8 &&
            bytes[0] == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47 &&
            bytes[4] == 0x0D && bytes[5] == 0x0A && bytes[6] == 0x1A && bytes[7] == 0x0A {
            return true
        }
        if bytes.count >= 2 && bytes[0] == 0x42 && bytes[1] == 0x4D {
            return true
        }
        return false
    }

    private static func normalizeImageDataForLiteRt(_ data: Data, maxLongEdge: CGFloat = 448) -> Data? {
        #if canImport(UIKit)
        if let image = UIImage(data: data) {
            let maxDim = max(image.size.width * image.scale, image.size.height * image.scale)
            if isSupportedLiteRtImageData(data) && maxDim <= maxLongEdge {
                return data
            }
            let targetSize = IosPhotoCompressor.computeTargetSize(size: image.size, maxLongEdge: maxLongEdge)
            let format = UIGraphicsImageRendererFormat.default()
            format.scale = 1.0
            let renderer = UIGraphicsImageRenderer(size: targetSize, format: format)
            let resized = renderer.image { _ in
                image.draw(in: CGRect(origin: .zero, size: targetSize))
            }
            return resized.jpegData(compressionQuality: 0.80)
        }
        #endif
        return isSupportedLiteRtImageData(data) ? data : nil
    }

    private func consumePreCancellation(_ askId: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelledAskIds.remove(askId) != nil
    }

    private func isCancelled(_ askId: String) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return cancelledAskIds.contains(askId)
    }

    private func finishTask(for askId: String, token: UUID) {
        lock.lock()
        if activeTasks[askId]?.token == token {
            activeTasks.removeValue(forKey: askId)
        }
        cancelledAskIds.remove(askId)
        lock.unlock()
    }
}

typealias IosLiteRtInferencePort = IosLiteRtInferenceAdapter

// MARK: - On-Device Die-Cut Sticker Cutout Processor (iOS Vision Subject Lift / MagicTouch Parity)

/// Extracts the primary foreground object into a transparent die-cut PNG sticker with a crisp
/// white contour (`sticker-obj-<uuid>.png`) matching Android `AndroidMagicTouchStickerProcessor`.
enum IosMagicTouchStickerProcessor {
    static func isStickerPhotoUri(_ uri: String?) -> Bool {
        guard let normalized = uri?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() else {
            return false
        }
        return normalized.contains("sticker-obj-") && normalized.hasSuffix(".png")
    }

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

        #if canImport(UIKit) && canImport(Vision) && canImport(CoreImage)
        guard #available(iOS 17.0, *) else { return nil }
        return await Task.detached(priority: .userInitiated) {
            let fileUrl: URL? = {
                if let url = URL(string: raw), url.isFileURL { return url }
                if FileManager.default.fileExists(atPath: raw) { return URL(fileURLWithPath: raw) }
                return nil
            }()
            guard let url = fileUrl,
                  let sourceImage = UIImage(contentsOfFile: url.path),
                  let ciSource = CIImage(image: sourceImage) else {
                return nil
            }

            let request = VNGenerateForegroundInstanceMaskRequest()
            let handler = VNImageRequestHandler(ciImage: ciSource, options: [:])
            do {
                try handler.perform([request])
                guard let observation = request.results?.first else { return nil }
                let allInstances = observation.allInstances
                guard !allInstances.isEmpty else { return nil }

                // Prefer the instance directly under the learner's focus tap point (0.5, 0.5 default)
                let chosenInstances: IndexSet = {
                    let instanceMap = observation.instanceMask
                    CVPixelBufferLockBaseAddress(instanceMap, .readOnly)
                    defer { CVPixelBufferUnlockBaseAddress(instanceMap, .readOnly) }
                    let w = CVPixelBufferGetWidth(instanceMap)
                    let h = CVPixelBufferGetHeight(instanceMap)
                    if let base = CVPixelBufferGetBaseAddress(instanceMap), w > 0, h > 0 {
                        let px = max(0, min(w - 1, Int(tapNormalizedX * CGFloat(w))))
                        let py = max(0, min(h - 1, Int((1.0 - tapNormalizedY) * CGFloat(h))))
                        let rowBytes = CVPixelBufferGetBytesPerRow(instanceMap)
                        let label = Int(base.load(fromByteOffset: py * rowBytes + px, as: UInt8.self))
                        if label > 0 && allInstances.contains(label) {
                            return IndexSet(integer: label)
                        }
                    }
                    return allInstances
                }()

                let maskBuffer = try observation.generateScaledMaskForImage(forInstances: chosenInstances, from: handler)
                let ciMask = CIImage(cvPixelBuffer: maskBuffer)
                let extent = ciSource.extent

                // Isolate subject pixels with transparent background
                guard let blend = CIFilter(name: "CIBlendWithMask") else { return nil }
                blend.setValue(ciSource, forKey: kCIInputImageKey)
                blend.setValue(CIImage.empty(), forKey: kCIInputBackgroundImageKey)
                blend.setValue(ciMask, forKey: kCIInputMaskImageKey)
                guard let cutoutCi = blend.outputImage?.cropped(to: extent) else { return nil }

                // Build crisp white die-cut outline behind the cutout via morphology dilation
                let borderRadius = max(6.0, min(18.0, min(extent.width, extent.height) * 0.028))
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

                let ciContext = CIContext(options: [.useSoftwareRenderer: false])
                guard let cgSticker = ciContext.createCGImage(stickerCi, from: extent) else { return nil }
                let fullSticker = UIImage(cgImage: cgSticker)

                let sidePx: CGFloat = batterySaver ? 384 : 512
                let format = UIGraphicsImageRendererFormat.default()
                format.scale = 1.0
                format.opaque = false
                let renderer = UIGraphicsImageRenderer(size: CGSize(width: sidePx, height: sidePx), format: format)
                let finalPngImage = renderer.image { _ in
                    let aspect = fullSticker.size.width / max(1, fullSticker.size.height)
                    let drawW: CGFloat = aspect >= 1 ? sidePx * 0.88 : sidePx * 0.88 * aspect
                    let drawH: CGFloat = aspect >= 1 ? sidePx * 0.88 / aspect : sidePx * 0.88
                    let rect = CGRect(
                        x: (sidePx - drawW) / 2,
                        y: (sidePx - drawH) / 2,
                        width: drawW,
                        height: drawH
                    )
                    fullSticker.draw(in: rect)
                }
                guard let pngData = finalPngImage.pngData() else { return nil }
                let dir = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
                    .appendingPathComponent("photos", isDirectory: true)
                try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                let outUrl = dir.appendingPathComponent("sticker-obj-\(UUID().uuidString).png")
                try pngData.write(to: outUrl, options: .atomic)
                return outUrl.absoluteString
            } catch {
                return nil
            }
        }.value
        #else
        return nil
        #endif
    }
}
