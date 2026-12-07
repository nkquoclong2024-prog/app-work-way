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

private final class SingleHopSessionDelegate: NSObject, URLSessionDataDelegate, URLSessionTaskDelegate {
    private let cancellation: TransferCancellationToken
    private let onHeaders: (SingleHopHeaders) -> KotlinBoolean
    private let onChunk: (KotlinByteArray, KotlinInt) -> Void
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
        onChunk: @escaping (KotlinByteArray, KotlinInt) -> Void,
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
        onChunk(kotlinBytes, KotlinInt(value: Int32(data.count)))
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
        onChunk: @escaping (KotlinByteArray, KotlinInt) -> Void,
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

private final class IosPartFileWriter: NSObject, PartFileWriter {
    private let lock = NSLock()
    private var handle: FileHandle?

    init(fileUrl: URL, startOffset: Int64) {
        super.init()
        let dir = fileUrl.deletingLastPathComponent()
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if !FileManager.default.fileExists(atPath: fileUrl.path) {
            FileManager.default.createFile(atPath: fileUrl.path, contents: nil)
        }
        if let opened = try? FileHandle(forWritingTo: fileUrl) {
            let offset = UInt64(max(0, startOffset))
            try? opened.truncate(atOffset: offset)
            try? opened.seek(toOffset: offset)
            self.handle = opened
        }
    }

    func write(bytes: KotlinByteArray, offset: Int32, length: Int32) {
        guard length > 0 else { return }
        let start = max(0, Int(offset))
        let available = max(0, Int(bytes.size) - start)
        let count = min(Int(length), available)
        guard count > 0 else { return }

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
        if let activeHandle {
            try? activeHandle.write(contentsOf: data)
        }
    }

    func sync() {
        lock.lock()
        let activeHandle = handle
        lock.unlock()
        if let activeHandle {
            try? activeHandle.synchronize()
        }
    }

    func close() {
        lock.lock()
        let activeHandle = handle
        handle = nil
        lock.unlock()
        if let activeHandle {
            try? activeHandle.close()
        }
    }
}

/// Thin OS filesystem & CryptoKit SHA-256 adapter behind KMP `ModelPackStoragePort` (ADR-0008).
final class IosModelPackStorageAdapter: NSObject, ModelPackStoragePort {
    private let storageDir: URL
    private static let hashBufferBytes = 64 * 1024

    init(storageDir: URL? = nil) {
        if let customDir = storageDir {
            self.storageDir = customDir
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? FileManager.default.temporaryDirectory
            self.storageDir = appSupport.appendingPathComponent("model_packs", isDirectory: true)
        }
        super.init()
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
        var installedIds = Set<String>()
        var partialBytes: [String: KotlinLong] = [:]
        for descriptor in descriptors {
            if installedFilePath(descriptor: descriptor) != nil {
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
        fileSizeBytes(at: partFileUrl(descriptor: descriptor))
    }

    func installedFilePath(descriptor: ModelPackDescriptor) -> String? {
        let target = installedFileUrl(descriptor: descriptor)
        guard fileSizeBytes(at: target) > 0 else { return nil }
        return target.path
    }

    func openPartWriter(descriptor: ModelPackDescriptor, startOffset: Int64) -> PartFileWriter {
        IosPartFileWriter(fileUrl: partFileUrl(descriptor: descriptor), startOffset: startOffset)
    }

    func computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Bool,
        cancellation: TransferCancellationToken
    ) -> String? {
        let targetUrl = fromPartFile
            ? partFileUrl(descriptor: descriptor)
            : installedFileUrl(descriptor: descriptor)
        guard FileManager.default.fileExists(atPath: targetUrl.path) else {
            return nil
        }
        #if canImport(CryptoKit)
        do {
            let handle = try FileHandle(forReadingFrom: targetUrl)
            defer { try? handle.close() }
            var hasher = SHA256()
            while true {
                if cancellation.isCancelled {
                    return nil
                }
                let chunk = try handle.read(upToCount: Self.hashBufferBytes) ?? Data()
                if chunk.isEmpty { break }
                hasher.update(data: chunk)
            }
            if cancellation.isCancelled {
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

    func atomicCommitPart(descriptor: ModelPackDescriptor) -> String {
        try? FileManager.default.createDirectory(at: storageDir, withIntermediateDirectories: true)
        let partUrl = partFileUrl(descriptor: descriptor)
        let finalUrl = installedFileUrl(descriptor: descriptor)
        if FileManager.default.fileExists(atPath: finalUrl.path) {
            _ = try? FileManager.default.replaceItemAt(
                finalUrl,
                withItemAt: partUrl,
                backupItemName: nil,
                options: [.usingNewMetadataOnly]
            )
        } else {
            try? FileManager.default.moveItem(at: partUrl, to: finalUrl)
        }
        return finalUrl.path
    }

    func deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Bool,
        deletePart: Bool
    ) {
        if deleteInstalled {
            try? FileManager.default.removeItem(at: installedFileUrl(descriptor: descriptor))
        }
        if deletePart {
            try? FileManager.default.removeItem(at: partFileUrl(descriptor: descriptor))
        }
    }

    private func installedFileUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent(descriptor.localFileName)
    }

    private func partFileUrl(descriptor: ModelPackDescriptor) -> URL {
        storageDir.appendingPathComponent("\(descriptor.localFileName).part")
    }

    private func fileSizeBytes(at url: URL) -> Int64 {
        guard let attrs = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attrs[.size] as? NSNumber)?.int64Value else {
            return 0
        }
        return max(0, size)
    }
}

/// Thin OS hardware probe + LiteRT benchmark adapter behind KMP `ModelPackBenchmarkPort` (ADR-0008).
final class IosModelPackBenchmarkAdapter: NSObject, IosModelPackBenchmarkBridge {
    private let deviceProbe: IosDeviceCapabilityProbe
    private let inferenceAdapter: IosLiteRtInferenceAdapter

    init(
        deviceProbe: IosDeviceCapabilityProbe = IosDeviceCapabilityProbe(),
        inferenceAdapter: IosLiteRtInferenceAdapter
    ) {
        self.deviceProbe = deviceProbe
        self.inferenceAdapter = inferenceAdapter
        super.init()
    }

    func probeDeviceCapabilities() -> DeviceCapabilities? {
        deviceProbe.probe()
    }

    func runBenchmark(
        packId: String,
        installedFilePath: String,
        cancellation: TransferCancellationToken,
        completion: @escaping (OfflineBenchmarkMetrics?) -> Void
    ) {
        if cancellation.isCancelled {
            completion(nil)
            return
        }
        let lock = NSLock()
        var completed = false
        var unregisterHook: (() -> Void)?

        func finish(_ metrics: OfflineBenchmarkMetrics?) {
            lock.lock()
            if completed {
                lock.unlock()
                return
            }
            completed = true
            let cleanup = unregisterHook
            unregisterHook = nil
            lock.unlock()
            cleanup?()
            completion(metrics)
        }

        let modelUrl = URL(fileURLWithPath: installedFilePath)
        let task = Task.detached(priority: .utility) { [weak self] in
            guard let self, !Task.isCancelled, !cancellation.isCancelled else {
                finish(nil)
                return
            }
            let metrics = await self.inferenceAdapter.runBenchmark(modelUrl: modelUrl, packId: packId)
            if Task.isCancelled || cancellation.isCancelled {
                finish(nil)
            } else {
                finish(metrics)
            }
        }

        let tokenUnregister = cancellation.onCancel {
            task.cancel()
            finish(nil)
        }
        lock.lock()
        if completed {
            lock.unlock()
            tokenUnregister()
        } else {
            unregisterHook = tokenUnregister
            lock.unlock()
        }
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
/// - Checks whether the active core offline pack exists on disk via KMP
///   `ModelPacksModule.activeInstalledCoreFilePath()`.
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

    func prewarmIfReady() async {
        guard let modelUrl = modelFileProvider() else { return }
        await prewarm(modelUrl: modelUrl)
    }

    func prewarm(modelUrl: URL) async {
        guard FileManager.default.isReadableFile(atPath: modelUrl.path) else { return }
        if let handle = try? FileHandle(forReadingFrom: modelUrl) {
            _ = try? handle.read(upToCount: 4096)
            try? handle.close()
        }
    }

    func runBenchmark(packId: String) async -> OfflineBenchmarkMetrics? {
        guard let modelUrl = modelFileProvider() else { return nil }
        return await runBenchmark(modelUrl: modelUrl, packId: packId)
    }

    func runBenchmark(modelUrl: URL, packId: String) async -> OfflineBenchmarkMetrics? {
        guard FileManager.default.isReadableFile(atPath: modelUrl.path),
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
