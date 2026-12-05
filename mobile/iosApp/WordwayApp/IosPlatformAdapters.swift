import AVFoundation
#if canImport(CoreImage)
import CoreImage
#endif
#if canImport(CryptoKit)
import CryptoKit
#endif
import Foundation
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

/// Native iOS `AVSpeechSynthesizer` TTS bridge (PRD F-16..F-20, EC-09).
@MainActor
final class IosTextToSpeechAdapter: NSObject {
    private let synthesizer = AVSpeechSynthesizer()
    var speechRate: Float = AVSpeechUtteranceDefaultSpeechRate
    var autoPlay: Bool = true
    var missingVoiceWarnings: [String] = []

    func hasVoice(for language: LanguageCode) -> Bool {
        AVSpeechSynthesisVoice(language: bcp47Tag(for: language)) != nil
    }

    func speak(text: String, language: LanguageCode, slow: Bool = false) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }

        let tag = bcp47Tag(for: language)
        if AVSpeechSynthesisVoice(language: tag) == nil {
            let warning = "Thiếu gói giọng đọc iOS cho '\(language.isoCode)'; đang dùng giọng mặc định."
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
                facePlateBlurApplied: applyPrivacyBlur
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
            facePlateBlurApplied: applyPrivacyBlur
        )
        return IosPrivacyBlurResult(
            payload: payload,
            facesDetected: 0,
            platesDetected: 0,
            totalRegionsBlurred: 0,
            usedDemoFallback: true
        )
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
