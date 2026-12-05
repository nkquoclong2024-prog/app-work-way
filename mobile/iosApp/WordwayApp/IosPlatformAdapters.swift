import AVFoundation
import Foundation
#if canImport(UIKit)
import UIKit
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
