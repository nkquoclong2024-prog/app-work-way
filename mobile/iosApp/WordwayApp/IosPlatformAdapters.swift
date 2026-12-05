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
        let appVersion =
            resolveConfigValue(key: "WORDWAY_APP_VERSION", bundle: bundle, environment: environment)
                ?? sanitizeConfigString(bundle.infoDictionary?["CFBundleShortVersionString"] as? String)
                ?? "1.0.0"

        return WordwayEndpointConfig.companion.fromRaw(
            cloudBaseUrl: cloudUrl,
            momentsBaseUrl: momentsUrl,
            appVersion: appVersion,
            attestationPlatform: CloudEngine.companion.ATTESTATION_PLATFORM_IOS
        )
    }

    static func devAttestationSecret(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment
    ) -> String? {
        resolveConfigValue(key: "WORDWAY_ATTESTATION_SECRET_DEV", bundle: bundle, environment: environment)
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
