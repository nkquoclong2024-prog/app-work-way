import Compression
import Foundation

private func fail(_ message: String) -> Never {
    fputs("FAIL: \(message)\n", stderr)
    exit(1)
}

private func assertEqual<T: Equatable>(_ actual: T, _ expected: T, _ label: String) {
    if actual != expected {
        fail("\(label): expected \(expected), got \(actual)")
    }
}

private func assertTrue(_ condition: Bool, _ label: String) {
    if !condition {
        fail(label)
    }
}

private func assertFalse(_ condition: Bool, _ label: String) {
    if condition {
        fail(label)
    }
}

private func assertNil<T>(_ value: T?, _ label: String) {
    if let value {
        fail("\(label): expected nil, got \(value)")
    }
}

private func assertThrows<E: Error>(
    _ label: String,
    match: (E) -> Bool,
    _ block: () throws -> Void
) {
    do {
        try block()
        fail("\(label): expected error of type \(E.self), but succeeded")
    } catch let error as E {
        if !match(error) {
            fail("\(label): unexpected error value \(error)")
        }
    } catch {
        fail("\(label): unexpected error type \(error)")
    }
}

private struct ZipTestEntry {
    let path: String
    let payload: Data
    let compressionMethod: UInt16
    let unixExternalAttributes: UInt32
    let overrideCrc32: UInt32?

    init(
        path: String,
        payload: Data,
        compressionMethod: UInt16 = 0,
        unixExternalAttributes: UInt32 = 0,
        overrideCrc32: UInt32? = nil
    ) {
        self.path = path
        self.payload = payload
        self.compressionMethod = compressionMethod
        self.unixExternalAttributes = unixExternalAttributes
        self.overrideCrc32 = overrideCrc32
    }
}

private enum TestZipBuilder {
    private static let crcTable: [UInt32] = {
        (0..<256).map { index in
            var value = UInt32(index)
            for _ in 0..<8 {
                if (value & 1) != 0 {
                    value = 0xEDB8_8320 ^ (value >> 1)
                } else {
                    value >>= 1
                }
            }
            return value
        }
    }()

    static func crc32(_ data: Data) -> UInt32 {
        var crc: UInt32 = 0xFFFF_FFFF
        for byte in data {
            let index = Int((crc ^ UInt32(byte)) & 0xFF)
            crc = crcTable[index] ^ (crc >> 8)
        }
        return crc ^ 0xFFFF_FFFF
    }

    static func deflateRaw(_ input: Data) -> Data {
        let streamPtr = UnsafeMutablePointer<compression_stream>.allocate(capacity: 1)
        defer { streamPtr.deallocate() }

        let initStatus = compression_stream_init(
            streamPtr,
            COMPRESSION_STREAM_ENCODE,
            COMPRESSION_ZLIB
        )
        assertEqual(initStatus, COMPRESSION_STATUS_OK, "Initialize raw DEFLATE encoder")
        defer { compression_stream_destroy(streamPtr) }

        let chunkSize = 16 * 1024
        let dstBuffer = UnsafeMutablePointer<UInt8>.allocate(capacity: chunkSize)
        defer { dstBuffer.deallocate() }

        var encoded = Data()
        input.withUnsafeBytes { rawSrc in
            let srcBase = rawSrc.bindMemory(to: UInt8.self).baseAddress
            streamPtr.pointee.src_ptr = srcBase ?? UnsafePointer<UInt8>(dstBuffer)
            streamPtr.pointee.src_size = input.count

            while true {
                streamPtr.pointee.dst_ptr = dstBuffer
                streamPtr.pointee.dst_size = chunkSize
                let status = compression_stream_process(
                    streamPtr,
                    Int32(COMPRESSION_STREAM_FINALIZE.rawValue)
                )
                let produced = chunkSize - streamPtr.pointee.dst_size
                if produced > 0 {
                    encoded.append(dstBuffer, count: produced)
                }
                if status == COMPRESSION_STATUS_END {
                    break
                }
                assertEqual(status, COMPRESSION_STATUS_OK, "Encode raw DEFLATE stream")
            }
        }
        return encoded
    }

    static func buildArchive(entries: [ZipTestEntry]) -> Data {
        var archive = Data()
        var centralDirectory = Data()

        for entry in entries {
            let nameData = Data(entry.path.utf8)
            let localHeaderOffset = UInt32(archive.count)
            let checksum = entry.overrideCrc32 ?? crc32(entry.payload)
            let compressedPayload: Data
            if entry.compressionMethod == 8 {
                compressedPayload = deflateRaw(entry.payload)
            } else {
                compressedPayload = entry.payload
            }

            // Local File Header
            appendUInt32LE(&archive, 0x0403_4B50)
            appendUInt16LE(&archive, 20)
            appendUInt16LE(&archive, 0)
            appendUInt16LE(&archive, entry.compressionMethod)
            appendUInt16LE(&archive, 0)
            appendUInt16LE(&archive, 0)
            appendUInt32LE(&archive, checksum)
            appendUInt32LE(&archive, UInt32(compressedPayload.count))
            appendUInt32LE(&archive, UInt32(entry.payload.count))
            appendUInt16LE(&archive, UInt16(nameData.count))
            appendUInt16LE(&archive, 0)
            archive.append(nameData)
            archive.append(compressedPayload)

            // Central Directory Header
            appendUInt32LE(&centralDirectory, 0x0201_4B50)
            appendUInt16LE(&centralDirectory, (3 << 8) | 20)
            appendUInt16LE(&centralDirectory, 20)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, entry.compressionMethod)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt32LE(&centralDirectory, checksum)
            appendUInt32LE(&centralDirectory, UInt32(compressedPayload.count))
            appendUInt32LE(&centralDirectory, UInt32(entry.payload.count))
            appendUInt16LE(&centralDirectory, UInt16(nameData.count))
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt16LE(&centralDirectory, 0)
            appendUInt32LE(&centralDirectory, entry.unixExternalAttributes)
            appendUInt32LE(&centralDirectory, localHeaderOffset)
            centralDirectory.append(nameData)
        }

        let centralOffset = UInt32(archive.count)
        let centralSize = UInt32(centralDirectory.count)
        archive.append(centralDirectory)

        // End of Central Directory (EOCD)
        appendUInt32LE(&archive, 0x0605_4B50)
        appendUInt16LE(&archive, 0)
        appendUInt16LE(&archive, 0)
        appendUInt16LE(&archive, UInt16(entries.count))
        appendUInt16LE(&archive, UInt16(entries.count))
        appendUInt32LE(&archive, centralSize)
        appendUInt32LE(&archive, centralOffset)
        appendUInt16LE(&archive, 0)

        return archive
    }

    private static func appendUInt16LE(_ buffer: inout Data, _ value: UInt16) {
        buffer.append(UInt8(value & 0xFF))
        buffer.append(UInt8((value >> 8) & 0xFF))
    }

    private static func appendUInt32LE(_ buffer: inout Data, _ value: UInt32) {
        buffer.append(UInt8(value & 0xFF))
        buffer.append(UInt8((value >> 8) & 0xFF))
        buffer.append(UInt8((value >> 16) & 0xFF))
        buffer.append(UInt8((value >> 24) & 0xFF))
    }
}

private final class LockedRecorder: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []

    func record(_ value: String) {
        lock.lock()
        items.append(value)
        lock.unlock()
    }

    var snapshot: [String] {
        lock.lock()
        defer { lock.unlock() }
        return items
    }
}

@main
struct VerifyIosOnnxSpeech {
    static func main() {
        let tempRoot = FileManager.default.temporaryDirectory
            .appendingPathComponent("wordway-ios-onnx-speech-\(UUID().uuidString)", isDirectory: true)
        do {
            try FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        } catch {
            fail("Failed to create temp directory: \(error)")
        }
        defer {
            try? FileManager.default.removeItem(at: tempRoot)
        }

        verifyValidStoredAndDeflateExtraction(in: tempRoot)
        verifyFailClosedZipSecurityAndCorruption(in: tempRoot)
        verifyManifestValidation(in: tempRoot)
        verifyPackRouterAndSessionRegistry(in: tempRoot)
        print("iOS ONNX speech ZIP extraction, backup exclusion, manifest & session eviction checks passed.")
    }

    private static func verifyValidStoredAndDeflateExtraction(in root: URL) {
        let fm = FileManager.default
        let storedSha = String(repeating: "a", count: 64)
        let manifestPayload = Data(
            """
            {
              "pack_id": "tts-supertonic3-multilang-v1",
              "onnx_files": ["weights/acoustic.onnx", "weights/vocoder.onnx"],
              "sample_rate_hz": 24000,
              "tokens_file": "tokens.txt"
            }
            """.utf8
        )
        let acousticPayload = Data("STORED-ONNX-ACOUSTIC-WEIGHTS-V1".utf8)
        let vocoderPayload = Data("STORED-ONNX-VOCODER-WEIGHTS-V1".utf8)
        let tokensPayload = Data("a 1\nb 2\n".utf8)

        let storedZipBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(path: "weights/", payload: Data(), compressionMethod: 0),
                ZipTestEntry(path: "manifest.json", payload: manifestPayload, compressionMethod: 0),
                ZipTestEntry(path: "weights/acoustic.onnx", payload: acousticPayload, compressionMethod: 0),
                ZipTestEntry(path: "weights/vocoder.onnx", payload: vocoderPayload, compressionMethod: 0),
                ZipTestEntry(path: "tokens.txt", payload: tokensPayload, compressionMethod: 0),
            ]
        )

        let storedZipUrl = root.appendingPathComponent("stored-pack.zip")
        let storedDestDir = root.appendingPathComponent("packs/tts-supertonic3", isDirectory: true)
        let storedStagingDir = root.appendingPathComponent(
            "packs/tts-supertonic3\(IosZipArchiveExtractor.stagingSuffix)",
            isDirectory: true
        )

        do {
            try storedZipBytes.write(to: storedZipUrl)
            let extractedPath = try IosZipArchiveExtractor.extractArchiveAtomically(
                archiveUrl: storedZipUrl,
                destinationDir: storedDestDir,
                verifiedSha256: "  \(storedSha.uppercased()) \n"
            )
            assertEqual(extractedPath, storedDestDir.path, "Stored ZIP returns destination path")
            assertFalse(
                fm.fileExists(atPath: storedStagingDir.path),
                "Stored ZIP cleans up .extracting staging directory"
            )

            let markerUrl = storedDestDir.appendingPathComponent(
                IosZipArchiveExtractor.verifiedMarkerFileName
            )
            assertTrue(fm.fileExists(atPath: markerUrl.path), "Stored ZIP writes verified marker")
            assertEqual(
                IosZipArchiveExtractor.readVerifiedMarkerSha256(at: storedDestDir),
                storedSha,
                "readVerifiedMarkerSha256 normalizes lowercase digest"
            )
            assertEqual(
                IosZipArchiveExtractor.verifiedDirectoryPath(
                    at: storedDestDir,
                    expectedSha256: storedSha.uppercased()
                ),
                storedDestDir.path,
                "verifiedDirectoryPath succeeds on matching digest"
            )
            assertNil(
                IosZipArchiveExtractor.verifiedDirectoryPath(
                    at: storedDestDir,
                    expectedSha256: String(repeating: "f", count: 64)
                ),
                "verifiedDirectoryPath rejects mismatched digest"
            )

            let resourceValues = try storedDestDir.resourceValues(forKeys: [.isExcludedFromBackupKey])
            assertEqual(
                resourceValues.isExcludedFromBackup,
                true,
                "Stored extracted directory sets isExcludedFromBackup == true"
            )
            assertEqual(
                try Data(contentsOf: storedDestDir.appendingPathComponent("weights/acoustic.onnx")),
                acousticPayload,
                "Stored acoustic.onnx content matches"
            )
            assertEqual(
                try Data(contentsOf: storedDestDir.appendingPathComponent("tokens.txt")),
                tokensPayload,
                "Stored tokens.txt content matches"
            )
        } catch {
            fail("Stored ZIP extraction threw unexpected error: \(error)")
        }

        // Valid Deflate (8) ZIP extraction + atomic replacement over existing directory.
        let deflateSha = String(repeating: "b", count: 64)
        let deflatePayload = Data(
            String(repeating: "WORDWAY-DEFLATE-ZIPFORMER-VI-ENCODER-WEIGHTS-", count: 1500).utf8
        )
        let asrManifest = Data(
            """
            {
              "pack_id": "asr-zipformer-vi-30m-v1",
              "onnx_files": ["encoder.onnx"],
              "sample_rate_hz": 16000,
              "tokens_file": "tokens.txt"
            }
            """.utf8
        )
        let deflateZipBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(path: "manifest.json", payload: asrManifest, compressionMethod: 8),
                ZipTestEntry(path: "encoder.onnx", payload: deflatePayload, compressionMethod: 8),
                ZipTestEntry(path: "tokens.txt", payload: Data("xin 1\nchao 2\n".utf8), compressionMethod: 8),
            ]
        )

        let deflateZipUrl = root.appendingPathComponent("deflate-pack.zip")
        let deflateDestDir = root.appendingPathComponent("packs/asr-zipformer-vi", isDirectory: true)
        let deflateStagingDir = root.appendingPathComponent(
            "packs/asr-zipformer-vi\(IosZipArchiveExtractor.stagingSuffix)",
            isDirectory: true
        )

        do {
            try fm.createDirectory(at: deflateDestDir, withIntermediateDirectories: true)
            let staleFile = deflateDestDir.appendingPathComponent("stale-old.onnx")
            try Data("stale".utf8).write(to: staleFile)

            try deflateZipBytes.write(to: deflateZipUrl)
            let extractedPath = try IosZipArchiveExtractor.extractArchiveAtomically(
                archiveUrl: deflateZipUrl,
                destinationDir: deflateDestDir,
                verifiedSha256: deflateSha
            )
            assertEqual(extractedPath, deflateDestDir.path, "Deflate ZIP returns destination path")
            assertFalse(
                fm.fileExists(atPath: deflateStagingDir.path),
                "Deflate ZIP removes .extracting directory"
            )
            assertFalse(
                fm.fileExists(atPath: staleFile.path),
                "Atomic replacement removes stale files from prior extraction"
            )
            assertEqual(
                try Data(contentsOf: deflateDestDir.appendingPathComponent("encoder.onnx")),
                deflatePayload,
                "Deflate encoder.onnx decompressed bytes match exactly"
            )
            assertEqual(
                IosZipArchiveExtractor.readVerifiedMarkerSha256(at: deflateDestDir),
                deflateSha,
                "Deflate ZIP marker SHA-256 matches"
            )
            assertEqual(
                IosZipArchiveExtractor.verifiedDirectoryPath(
                    at: deflateDestDir,
                    expectedSha256: deflateSha
                ),
                deflateDestDir.path,
                "Deflate verifiedDirectoryPath succeeds"
            )
            let resourceValues = try deflateDestDir.resourceValues(forKeys: [.isExcludedFromBackupKey])
            assertEqual(
                resourceValues.isExcludedFromBackup,
                true,
                "Deflate extracted directory sets isExcludedFromBackup == true"
            )
        } catch {
            fail("Deflate ZIP extraction threw unexpected error: \(error)")
        }
    }

    private static func verifyFailClosedZipSecurityAndCorruption(in root: URL) {
        let fm = FileManager.default
        let sha = String(repeating: "c", count: 64)
        let badDir = root.appendingPathComponent("bad-archives", isDirectory: true)
        do {
            try fm.createDirectory(at: badDir, withIntermediateDirectories: true)
        } catch {
            fail("Failed to create bad-archives dir: \(error)")
        }

        func expectRejected(
            name: String,
            bytes: Data,
            verifiedSha256: String = sha,
            match: (IosZipArchiveError) -> Bool
        ) {
            let zipUrl = badDir.appendingPathComponent("\(name).zip")
            let destDir = badDir.appendingPathComponent("dest-\(name)", isDirectory: true)
            let stagingDir = badDir.appendingPathComponent(
                "dest-\(name)\(IosZipArchiveExtractor.stagingSuffix)",
                isDirectory: true
            )
            do {
                try bytes.write(to: zipUrl)
            } catch {
                fail("Failed writing fixture \(name): \(error)")
            }
            assertThrows("Reject \(name)", match: match) {
                try IosZipArchiveExtractor.extractArchiveAtomically(
                    archiveUrl: zipUrl,
                    destinationDir: destDir,
                    verifiedSha256: verifiedSha256
                )
            }
            assertFalse(
                fm.fileExists(atPath: stagingDir.path),
                "Staging dir cleaned up on rejected archive \(name)"
            )
            assertFalse(
                fm.fileExists(atPath: destDir.path),
                "Destination dir not created on rejected archive \(name)"
            )
        }

        // 1. Zip-slip traversal (`../../evil.txt`)
        let zipSlipBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(path: "../../evil.txt", payload: Data("pwn".utf8), compressionMethod: 0),
            ]
        )
        expectRejected(name: "zip-slip", bytes: zipSlipBytes) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }
        assertFalse(
            fm.fileExists(atPath: root.appendingPathComponent("evil.txt").path),
            "Zip-slip never writes outside destination root"
        )

        // 2. Absolute entry path (`/etc/passwd`)
        let absPathBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(path: "/etc/passwd", payload: Data("root:x:0:0".utf8), compressionMethod: 0),
            ]
        )
        expectRejected(name: "abs-path", bytes: absPathBytes) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 3. Marker file smuggling (`.wordway-verified-sha256`)
        let markerSmuggleBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(
                    path: IosZipArchiveExtractor.verifiedMarkerFileName,
                    payload: Data("fake-sha\n".utf8),
                    compressionMethod: 0
                ),
            ]
        )
        expectRejected(name: "marker-smuggle", bytes: markerSmuggleBytes) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 4. Unix symlink entry (`0o120777 << 16`)
        let symlinkBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(
                    path: "model.onnx",
                    payload: Data("/etc/hosts".utf8),
                    compressionMethod: 0,
                    unixExternalAttributes: UInt32(0o120_777) << 16
                ),
            ]
        )
        expectRejected(name: "symlink", bytes: symlinkBytes) {
            if case .unsafeEntryPath = $0 { return true }
            return false
        }

        // 5. Empty archive (0 bytes)
        expectRejected(name: "empty", bytes: Data()) {
            $0 == .emptyArchive
        }

        // 6. Corrupt / non-ZIP garbage bytes
        expectRejected(name: "corrupt", bytes: Data("NOT-A-VALID-ZIP-ARCHIVE-AT-ALL-1234567890".utf8)) {
            if case .invalidArchive = $0 { return true }
            return false
        }

        // 7. Truncated ZIP archive
        let validBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(path: "model.onnx", payload: Data("onnx-payload-bytes".utf8), compressionMethod: 8),
            ]
        )
        let truncatedBytes = validBytes.prefix(max(1, validBytes.count / 2))
        expectRejected(name: "truncated", bytes: Data(truncatedBytes)) {
            if case .invalidArchive = $0 { return true }
            return false
        }

        // 8. CRC-32 mismatch
        let badCrcBytes = TestZipBuilder.buildArchive(
            entries: [
                ZipTestEntry(
                    path: "model.onnx",
                    payload: Data("onnx-payload-bytes".utf8),
                    compressionMethod: 0,
                    overrideCrc32: 0xDEAD_BEEF
                ),
            ]
        )
        expectRejected(name: "crc-mismatch", bytes: badCrcBytes) {
            if case .checksumMismatch = $0 { return true }
            return false
        }

        // 9. Blank verifiedSha256 digest
        expectRejected(name: "blank-digest", bytes: validBytes, verifiedSha256: "   ") {
            $0 == .invalidVerifiedDigest
        }
    }

    private static func verifyManifestValidation(in root: URL) {
        let fm = FileManager.default
        let manifestsRoot = root.appendingPathComponent("manifests", isDirectory: true)

        // Valid manifest directory
        let validDir = manifestsRoot.appendingPathComponent("valid", isDirectory: true)
        do {
            try fm.createDirectory(
                at: validDir.appendingPathComponent("models", isDirectory: true),
                withIntermediateDirectories: true
            )
            try Data("onnx-bytes".utf8).write(
                to: validDir.appendingPathComponent("models/decoder.onnx")
            )
            try Data("tok 1\n".utf8).write(to: validDir.appendingPathComponent("tokens.txt"))
            try Data(
                """
                {
                  "pack_id": "asr-whisper-base-multilang-v1",
                  "onnx_files": ["models/decoder.onnx"],
                  "sample_rate_hz": 16000,
                  "tokens_file": "tokens.txt"
                }
                """.utf8
            ).write(to: validDir.appendingPathComponent("manifest.json"))

            let parsed = try IosOnnxSpeechPackManifest.loadAndValidate(
                in: validDir,
                expectedPackId: IosOnnxSpeechPackRouter.asrWhisperBasePackId
            )
            assertEqual(parsed.packId, IosOnnxSpeechPackRouter.asrWhisperBasePackId, "Manifest packId")
            assertEqual(parsed.onnxFiles, ["models/decoder.onnx"], "Manifest onnxFiles")
            assertEqual(parsed.sampleRateHz, 16000, "Manifest sampleRateHz")
            assertEqual(parsed.tokensFile, "tokens.txt", "Manifest tokensFile")
            assertEqual(parsed.resolvedOnnxFileUrls(in: validDir).count, 1, "Resolved ONNX file count")
            assertTrue(
                parsed.resolvedOnnxFileUrls(in: validDir)[0].path.hasSuffix("models/decoder.onnx"),
                "Resolved ONNX file URL suffix"
            )
            assertTrue(
                parsed.resolvedTokensFileUrl(in: validDir)?.path.hasSuffix("tokens.txt") == true,
                "Resolved tokens file URL suffix"
            )
        } catch {
            fail("Valid manifest parsing failed unexpectedly: \(error)")
        }

        // Pack ID mismatch rejected fail-closed
        assertThrows("Reject packId mismatch", match: { (err: IosOnnxSpeechManifestError) in
            if case .packIdMismatch = err { return true }
            return false
        }) {
            _ = try IosOnnxSpeechPackManifest.loadAndValidate(
                in: validDir,
                expectedPackId: IosOnnxSpeechPackRouter.ttsSupertonic3PackId
            )
        }

        // Missing referenced .onnx file rejected fail-closed
        let missingOnnxDir = manifestsRoot.appendingPathComponent("missing-onnx", isDirectory: true)
        do {
            try fm.createDirectory(at: missingOnnxDir, withIntermediateDirectories: true)
            try Data(
                """
                {
                  "pack_id": "tts-vieneu-v3-nano-vi-v1",
                  "onnx_files": ["missing.onnx"],
                  "sample_rate_hz": 24000
                }
                """.utf8
            ).write(to: missingOnnxDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating missing-onnx fixture: \(error)")
        }
        assertThrows("Reject missing .onnx file", match: { (err: IosOnnxSpeechManifestError) in
            if case .missingReferencedFile(let path) = err {
                return path == "missing.onnx"
            }
            return false
        }) {
            _ = try IosOnnxSpeechPackManifest.loadAndValidate(in: missingOnnxDir)
        }

        // Path traversal (`../escape.onnx`) rejected fail-closed even if outside file exists
        let traversalDir = manifestsRoot.appendingPathComponent("traversal", isDirectory: true)
        do {
            try fm.createDirectory(at: traversalDir, withIntermediateDirectories: true)
            try Data("outside-onnx".utf8).write(
                to: manifestsRoot.appendingPathComponent("escape.onnx")
            )
            try Data(
                """
                {
                  "pack_id": "tts-vieneu-v3-nano-vi-v1",
                  "onnx_files": ["../escape.onnx"],
                  "sample_rate_hz": 24000
                }
                """.utf8
            ).write(to: traversalDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating traversal fixture: \(error)")
        }
        assertThrows("Reject ../ path traversal in manifest", match: { (err: IosOnnxSpeechManifestError) in
            if case .unsafeRelativePath = err { return true }
            return false
        }) {
            _ = try IosOnnxSpeechPackManifest.loadAndValidate(in: traversalDir)
        }

        // Non-.onnx file in onnx_files rejected fail-closed
        let nonOnnxDir = manifestsRoot.appendingPathComponent("non-onnx", isDirectory: true)
        do {
            try fm.createDirectory(at: nonOnnxDir, withIntermediateDirectories: true)
            try Data("not-onnx".utf8).write(to: nonOnnxDir.appendingPathComponent("model.bin"))
            try Data(
                """
                {
                  "pack_id": "tts-vieneu-v3-nano-vi-v1",
                  "onnx_files": ["model.bin"],
                  "sample_rate_hz": 24000
                }
                """.utf8
            ).write(to: nonOnnxDir.appendingPathComponent("manifest.json"))
        } catch {
            fail("Failed creating non-onnx fixture: \(error)")
        }
        assertThrows("Reject non-.onnx entry in onnx_files", match: { (err: IosOnnxSpeechManifestError) in
            if case .unsafeRelativePath = err { return true }
            return false
        }) {
            _ = try IosOnnxSpeechPackManifest.loadAndValidate(in: nonOnnxDir)
        }
    }

    private static func verifyPackRouterAndSessionRegistry(in root: URL) {
        // Router role and language matrix
        assertEqual(
            IosOnnxSpeechPackRouter.role(forPackId: IosOnnxSpeechPackRouter.ttsSupertonic3PackId),
            .tts,
            "supertonic3 role is .tts"
        )
        assertEqual(
            IosOnnxSpeechPackRouter.role(forPackId: IosOnnxSpeechPackRouter.ttsVieneuNanoPackId),
            .tts,
            "vieneu-nano role is .tts"
        )
        assertEqual(
            IosOnnxSpeechPackRouter.role(forPackId: IosOnnxSpeechPackRouter.asrZipformerViPackId),
            .asr,
            "zipformer-vi role is .asr"
        )
        assertEqual(
            IosOnnxSpeechPackRouter.role(forPackId: IosOnnxSpeechPackRouter.asrWhisperBasePackId),
            .asr,
            "whisper-base role is .asr"
        )
        assertNil(
            IosOnnxSpeechPackRouter.role(forPackId: "unknown-pack"),
            "unknown pack returns nil role"
        )
        assertTrue(
            IosOnnxSpeechPackRouter.supportsLanguage(
                packId: IosOnnxSpeechPackRouter.ttsSupertonic3PackId,
                isoCode: "fr-FR"
            ),
            "supertonic3 supports all 6 languages including fr-FR"
        )
        assertTrue(
            IosOnnxSpeechPackRouter.supportsLanguage(
                packId: IosOnnxSpeechPackRouter.ttsVieneuNanoPackId,
                isoCode: "vi-VN"
            ),
            "vieneu-nano supports vi-VN"
        )
        assertFalse(
            IosOnnxSpeechPackRouter.supportsLanguage(
                packId: IosOnnxSpeechPackRouter.ttsVieneuNanoPackId,
                isoCode: "ja"
            ),
            "vieneu-nano does not support ja"
        )
        assertTrue(
            IosOnnxSpeechPackRouter.supportsLanguage(
                packId: IosOnnxSpeechPackRouter.asrZipformerViPackId,
                isoCode: "vi"
            ),
            "zipformer-vi supports vi"
        )
        assertFalse(
            IosOnnxSpeechPackRouter.supportsLanguage(
                packId: IosOnnxSpeechPackRouter.asrZipformerViPackId,
                isoCode: "en"
            ),
            "zipformer-vi does not support en"
        )

        // Session registry loadPack / evictPack / evictAllSessions
        let fm = FileManager.default
        let ttsDir = root.appendingPathComponent("registry/tts-pack", isDirectory: true)
        let asrDir = root.appendingPathComponent("registry/asr-pack", isDirectory: true)
        do {
            for (dir, packId) in [
                (ttsDir, IosOnnxSpeechPackRouter.ttsSupertonic3PackId),
                (asrDir, IosOnnxSpeechPackRouter.asrZipformerViPackId),
            ] {
                try fm.createDirectory(at: dir, withIntermediateDirectories: true)
                try Data("onnx-session-bytes".utf8).write(
                    to: dir.appendingPathComponent("model.onnx")
                )
                try Data(
                    """
                    {
                      "pack_id": "\(packId)",
                      "onnx_files": ["model.onnx"],
                      "sample_rate_hz": 16000
                    }
                    """.utf8
                ).write(to: dir.appendingPathComponent("manifest.json"))
            }
        } catch {
            fail("Failed creating session registry fixtures: \(error)")
        }

        let evictedRecorder = LockedRecorder()
        let registry = IosOnnxSpeechSessionRegistry { packId in
            evictedRecorder.record(packId)
        }
        assertEqual(registry.activePackIds, Set<String>(), "Registry starts empty")
        assertEqual(registry.evictionCount, 0, "Registry evictionCount starts at 0")

        do {
            let loadedTts = try registry.loadPack(
                packId: IosOnnxSpeechPackRouter.ttsSupertonic3PackId,
                directoryPath: ttsDir.path
            )
            assertEqual(
                loadedTts.packId,
                IosOnnxSpeechPackRouter.ttsSupertonic3PackId,
                "loadPack returns loaded TTS pack"
            )
            let loadedAsr = try registry.loadPack(
                packId: IosOnnxSpeechPackRouter.asrZipformerViPackId,
                directoryPath: asrDir.path
            )
            assertEqual(
                loadedAsr.packId,
                IosOnnxSpeechPackRouter.asrZipformerViPackId,
                "loadPack returns loaded ASR pack"
            )
        } catch {
            fail("Session registry loadPack failed unexpectedly: \(error)")
        }

        assertEqual(
            registry.activePackIds,
            Set([
                IosOnnxSpeechPackRouter.ttsSupertonic3PackId,
                IosOnnxSpeechPackRouter.asrZipformerViPackId,
            ]),
            "Registry tracks both active packs"
        )
        assertTrue(
            registry.loadedPack(for: IosOnnxSpeechPackRouter.ttsSupertonic3PackId) != nil,
            "loadedPack returns tracked TTS pack"
        )

        // Failed loadPack must not corrupt active sessions
        assertThrows("loadPack rejects missing directory", match: { (err: IosOnnxSpeechManifestError) in
            if case .directoryMissing = err { return true }
            return false
        }) {
            _ = try registry.loadPack(
                packId: IosOnnxSpeechPackRouter.asrWhisperBasePackId,
                directoryPath: root.appendingPathComponent("does-not-exist").path
            )
        }
        assertEqual(registry.activePackIds.count, 2, "Failed loadPack keeps activePackIds intact")

        // evictAllSessions clears active sessions, increments evictionCount, and fires callbacks
        registry.evictAllSessions()
        assertEqual(registry.activePackIds, Set<String>(), "evictAllSessions empties activePackIds")
        assertEqual(registry.evictionCount, 1, "evictAllSessions increments evictionCount")
        assertEqual(
            Set(evictedRecorder.snapshot),
            Set([
                IosOnnxSpeechPackRouter.ttsSupertonic3PackId,
                IosOnnxSpeechPackRouter.asrZipformerViPackId,
            ]),
            "evictAllSessions notifies onEvictPack for all active packs"
        )
        assertNil(
            registry.loadedPack(for: IosOnnxSpeechPackRouter.ttsSupertonic3PackId),
            "loadedPack returns nil after eviction"
        )

        // Calling evictAllSessions again increments evictionCount deterministically
        registry.evictAllSessions()
        assertEqual(registry.evictionCount, 2, "Repeated evictAllSessions increments evictionCount")
    }
}
