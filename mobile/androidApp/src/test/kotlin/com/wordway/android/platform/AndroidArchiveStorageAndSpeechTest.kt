package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private fun computeSha256(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { b -> "%02x".format(Locale.US, b) }

private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
    val baos = ByteArrayOutputStream()
    ZipOutputStream(baos).use { zos ->
        for ((name, data) in entries) {
            zos.putNextEntry(ZipEntry(name))
            if (!name.endsWith("/")) {
                zos.write(data)
            }
            zos.closeEntry()
        }
    }
    return baos.toByteArray()
}

private fun archiveSpeechDescriptor(
    id: String = "tts-supertonic3-multilang-v1",
    checksumSha256: String,
    sizeBytes: Long,
    role: ModelPackRole = ModelPackRole.SPEECH_TTS,
): ModelPackDescriptor =
    ModelPackDescriptor(
        id = id,
        tier = ModelPackTier.TARGET_LANGUAGE,
        targetLanguage = null,
        displayName = "Speech Pack $id",
        version = "1.0.0",
        sizeBytes = sizeBytes,
        checksumSha256 = checksumSha256,
        fileName = "$id.zip",
        localFileName = id,
        licenseSpdx = "OpenRAIL-M",
        packRole = role,
        archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
        extractedSizeBytes = sizeBytes * 2L,
        supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
    )

class AndroidArchiveStorageAndSpeechTest {
    @Test
    fun `valid ZIP archive commits atomically with verified marker, scans cleanly, and deletes recursively`() {
        val tempDir = Files.createTempDirectory("wordway-zip-valid").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val manifestBytes = """{"packId":"tts-supertonic3-multilang-v1","models":["acoustic.onnx"]}""".toByteArray()
            val modelBytes = byteArrayOf(0x08, 0x09, 0x10, 0x11, 0x12, 0x13)
            val zipBytes =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to manifestBytes,
                        "weights/acoustic.onnx" to modelBytes,
                    ),
                )
            val expectedSha = computeSha256(zipBytes)
            val desc = archiveSpeechDescriptor(checksumSha256 = expectedSha, sizeBytes = zipBytes.size.toLong())

            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(zipBytes, 0, zipBytes.size)
                writer.sync()
            }
            assertEquals(expectedSha, storage.computeSha256Hex(desc, fromPartFile = true))

            val committedPath = storage.atomicCommitPart(desc)
            val expectedDir = File(tempDir, desc.localFileName)

            assertEquals(expectedDir.absolutePath, committedPath)
            assertEquals(expectedDir.absolutePath, storage.installedDirectoryPath(desc))
            assertEquals(expectedDir.absolutePath, storage.installedFilePath(desc))
            assertTrue(expectedDir.isDirectory)
            assertFalse(File(tempDir, "${desc.localFileName}.part").exists())
            assertFalse(File(tempDir, "${desc.localFileName}.extracting").exists())

            assertContentEquals(manifestBytes, File(expectedDir, "manifest.json").readBytes())
            assertContentEquals(modelBytes, File(expectedDir, "weights/acoustic.onnx").readBytes())

            val marker = File(expectedDir, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
            assertTrue(marker.isFile)
            assertEquals(expectedSha, marker.readText().trim())

            val scan = storage.scanFiles(listOf(desc))
            assertEquals(setOf(desc.id), scan.installedPackIds)
            assertTrue(scan.partialBytesByPackId.isEmpty())
            assertEquals(expectedSha, storage.computeSha256Hex(desc, fromPartFile = false))

            // Corrupt/remove marker -> fails closed so startup reconciliation drops incomplete extractions
            assertTrue(marker.delete())
            assertNull(storage.installedDirectoryPath(desc))
            assertNull(storage.installedFilePath(desc))
            assertNull(storage.computeSha256Hex(desc, fromPartFile = false))
            assertTrue(storage.scanFiles(listOf(desc)).installedPackIds.isEmpty())

            // Recursive deletion cleans entire extracted directory tree
            storage.deletePackFiles(desc, deleteInstalled = true, deletePart = true)
            assertFalse(expectedDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `zip-slip malicious entry fails closed without escaping storage dir and cleans staging`() {
        val outerDir = Files.createTempDirectory("wordway-zip-slip-root").toFile()
        val storageDir = File(outerDir, "packs").apply { mkdirs() }
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = storageDir)
            val maliciousZip =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to """{"models":["ok.onnx"]}""".toByteArray(),
                        "../../evil.txt" to "pwned".toByteArray(),
                    ),
                )
            val desc =
                archiveSpeechDescriptor(
                    id = "evil-pack",
                    checksumSha256 = computeSha256(maliciousZip),
                    sizeBytes = maliciousZip.size.toLong(),
                )

            storage.openPartWriter(desc, startOffset = 0L).use { writer ->
                writer.write(maliciousZip, 0, maliciousZip.size)
                writer.sync()
            }

            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(desc)
            }

            assertFalse(File(outerDir, "evil.txt").exists(), "Zip-slip must never write outside target dir")
            assertFalse(File(storageDir, "evil.txt").exists(), "Zip-slip must never escape into storageDir")
            assertFalse(File(storageDir, desc.localFileName).exists(), "Failed commit must not publish target dir")
            assertFalse(
                File(storageDir, "${desc.localFileName}.extracting").exists(),
                "Staging dir must be cleaned up on zip-slip rejection",
            )
            assertNull(storage.installedDirectoryPath(desc))
        } finally {
            outerDir.deleteRecursively()
        }
    }

    @Test
    fun `corrupt and truncated ZIP archives fail closed and clean staging directory`() {
        val tempDir = Files.createTempDirectory("wordway-zip-corrupt").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)

            // 1. Non-ZIP garbage bytes
            val garbage = "not-a-valid-zip-archive-payload".toByteArray()
            val garbageDesc =
                archiveSpeechDescriptor(
                    id = "corrupt-garbage-pack",
                    checksumSha256 = computeSha256(garbage),
                    sizeBytes = garbage.size.toLong(),
                )
            storage.openPartWriter(garbageDesc, startOffset = 0L).use { it.write(garbage, 0, garbage.size) }

            assertFailsWith<Exception> {
                storage.atomicCommitPart(garbageDesc)
            }
            assertFalse(File(tempDir, "${garbageDesc.localFileName}.extracting").exists())
            assertFalse(File(tempDir, garbageDesc.localFileName).exists())

            // 2. Truncated ZIP bytes (cut off Central Directory & tail)
            val validZip =
                buildZipBytes(
                    linkedMapOf(
                        "manifest.json" to """{"models":["m.onnx"]}""".toByteArray(),
                        "m.onnx" to ByteArray(2048) { idx -> (idx % 251).toByte() },
                    ),
                )
            val truncated = validZip.copyOf(validZip.size / 2)
            val truncatedDesc =
                archiveSpeechDescriptor(
                    id = "corrupt-truncated-pack",
                    checksumSha256 = computeSha256(truncated),
                    sizeBytes = truncated.size.toLong(),
                )
            storage.openPartWriter(truncatedDesc, startOffset = 0L).use { it.write(truncated, 0, truncated.size) }

            assertFailsWith<Exception> {
                storage.atomicCommitPart(truncatedDesc)
            }
            assertFalse(File(tempDir, "${truncatedDesc.localFileName}.extracting").exists())
            assertFalse(File(tempDir, truncatedDesc.localFileName).exists())
            assertNull(storage.installedDirectoryPath(truncatedDesc))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `atomicCommitPart replaces existing extracted ZIP directory cleanly without leftovers`() {
        val tempDir = Files.createTempDirectory("wordway-zip-replace").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val v1Zip = buildZipBytes(mapOf("manifest.json" to "v1".toByteArray(), "old.onnx" to byteArrayOf(1)))
            val v1Desc =
                archiveSpeechDescriptor(
                    id = "upgrade-pack",
                    checksumSha256 = computeSha256(v1Zip),
                    sizeBytes = v1Zip.size.toLong(),
                )
            storage.openPartWriter(v1Desc, 0L).use { it.write(v1Zip, 0, v1Zip.size) }
            storage.atomicCommitPart(v1Desc)
            assertNotNull(storage.installedDirectoryPath(v1Desc))

            val v2Zip = buildZipBytes(mapOf("manifest.json" to "v2".toByteArray(), "new.onnx" to byteArrayOf(2, 3)))
            val v2Sha = computeSha256(v2Zip)
            val v2Desc =
                archiveSpeechDescriptor(
                    id = "upgrade-pack",
                    checksumSha256 = v2Sha,
                    sizeBytes = v2Zip.size.toLong(),
                )
            storage.openPartWriter(v2Desc, 0L).use { it.write(v2Zip, 0, v2Zip.size) }
            val committed = storage.atomicCommitPart(v2Desc)

            val dir = File(committed)
            assertTrue(File(dir, "new.onnx").isFile)
            assertFalse(File(dir, "old.onnx").exists())
            assertEquals("v2", File(dir, "manifest.json").readText())
            assertEquals(v2Sha, storage.computeSha256Hex(v2Desc, fromPartFile = false))
            assertFalse(File(tempDir, "${v2Desc.localFileName}.replacing").exists())
            assertFalse(File(tempDir, "${v2Desc.localFileName}.extracting").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `onnx TTS runner caches session, plays PCM, evicts on Gemma 4 start, and falls back on low RAM`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-tts-pack").toFile()
            try {
                File(packDir, "manifest.json").writeText(
                    """
                    {
                      "packId": "${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}",
                      "role": "tts",
                      "architecture": "supertonic3",
                      "sampleRateHz": 24000,
                      "models": ["supertonic3.onnx"]
                    }
                    """.trimIndent(),
                )
                File(packDir, "supertonic3.onnx").writeBytes(byteArrayOf(0x08, 0x01, 0x12, 0x04))

                val fakeEngine =
                    FakeOnnxSessionEngine(
                        floatOutput =
                            OnnxFloatTensor(
                                data = floatArrayOf(0.1f, -0.2f, 0.3f, 0.0f),
                                shape = longArrayOf(1, 4),
                            ),
                    )
                val fakePlayer = FakePcmAudioPlayer()
                val osFallback = FakeOsTtsPort()
                val gate = SpeechMemoryGate(isLowRamConstrained = { true })

                val ttsRunner =
                    AndroidOnnxTtsRunner(
                        sessionEngine = fakeEngine,
                        audioPlayer = fakePlayer,
                    )
                assertTrue(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )

                val composite =
                    CompositeNeuralTextToSpeechPort(
                        neuralRunner = ttsRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                    )

                composite.speak("Xin chào", LanguageCode.VI, 1.0f, null)
                composite.speak("Cà phê sữa", LanguageCode.VI, 1.1f, null)

                assertEquals(1, fakeEngine.createdCount.get(), "ONNX session should be cached across TTS calls")
                assertEquals(2, fakePlayer.playedClips.size)
                assertEquals(24_000, fakePlayer.playedClips[0].second)
                assertEquals(0, osFallback.spokenTexts.size)
                assertEquals(0, fakeEngine.closedCount.get())

                // Gemma 4 inference begins on <= 6 GB RAM device -> evict native OrtSession immediately
                gate.onBeforeCoreInference()
                assertEquals(1, fakeEngine.closedCount.get(), "Gemma 4 gate must close cached ONNX TTS sessions")

                // Mid-inference TTS routes directly to OS fallback without reopening ONNX session
                composite.speak("Trà đá", LanguageCode.VI, 1.0f, null)
                assertEquals(listOf("Trà đá"), osFallback.spokenTexts)
                assertEquals(1, fakeEngine.createdCount.get())

                // After Gemma 4 finishes -> ONNX reloads cleanly
                gate.onAfterCoreInference()
                composite.speak("Bánh mì", LanguageCode.VI, 1.0f, null)
                assertEquals(2, fakeEngine.createdCount.get())
                assertEquals(3, fakePlayer.playedClips.size)
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `onnx TTS runner falls back immediately to OS TTS when manifest or model is missing or session throws`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-tts-fallback").toFile()
            try {
                // Missing referenced .onnx file
                File(packDir, "manifest.json").writeText(
                    """{"packId":"${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}","models":["missing.onnx"]}""",
                )
                val fakeEngine = FakeOnnxSessionEngine(shouldThrowOnCreate = true)
                val fakePlayer = FakePcmAudioPlayer()
                val osFallback = FakeOsTtsPort()
                val gate = SpeechMemoryGate(isLowRamConstrained = { false })

                val ttsRunner = AndroidOnnxTtsRunner(sessionEngine = fakeEngine, audioPlayer = fakePlayer)
                assertFalse(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )

                val composite =
                    CompositeNeuralTextToSpeechPort(
                        neuralRunner = ttsRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                    )

                composite.speak("Bonjour", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour"), osFallback.spokenTexts)
                assertEquals(
                    0,
                    fakeEngine.createdCount.get(),
                    "Missing .onnx must not even attempt OrtSession creation",
                )

                // Present .onnx file, but OrtSession throws -> still falls back seamlessly to OS TTS
                File(packDir, "missing.onnx").writeBytes(byteArrayOf(0x01, 0x02, 0x03))
                assertTrue(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )
                composite.speak("Merci", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour", "Merci"), osFallback.spokenTexts)
                assertEquals(0, fakePlayer.playedClips.size)
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `onnx ASR runner transcribes PCM via tokens, evicts immediately on low RAM, and falls back when gated`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-asr-pack").toFile()
            try {
                File(packDir, "manifest.json").writeText(
                    """
                    {
                      "packId": "${ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID}",
                      "role": "asr",
                      "architecture": "zipformer",
                      "sampleRateHz": 16000,
                      "models": ["encoder.onnx"],
                      "tokensFile": "tokens.txt"
                    }
                    """.trimIndent(),
                )
                File(packDir, "encoder.onnx").writeBytes(byteArrayOf(0x08, 0x02, 0x10))
                File(packDir, "tokens.txt").writeText("<blk> 0\n▁xin 1\n▁chào 2\n")

                // 4 frames x 3 vocab logits -> argmax sequence [1, 1, 0, 2] -> CTC collapse "xin chào"
                val logits =
                    floatArrayOf(
                        0.1f,
                        5.0f,
                        0.2f,
                        0.1f,
                        4.8f,
                        0.2f,
                        6.0f,
                        0.1f,
                        0.2f,
                        0.1f,
                        0.2f,
                        5.5f,
                    )
                val fakeEngine =
                    FakeOnnxSessionEngine(
                        floatOutput = OnnxFloatTensor(data = logits, shape = longArrayOf(1, 4, 3)),
                    )
                val fakeCapture = FakeAsrAudioCapturePort(pcmSamples = floatArrayOf(0.2f, -0.1f, 0.3f, 0.15f))
                val osFallback = FakeOsAsrPort(result = SpeechRecognitionResult.Transcript("os-fallback"))
                val gate = SpeechMemoryGate(isLowRamConstrained = { true })

                val asrRunner =
                    AndroidOnnxAsrRunner(
                        sessionEngine = fakeEngine,
                        audioCapture = fakeCapture,
                        shouldEvictAfterTurn = { true },
                    )
                val composite =
                    CompositeNeuralSpeechRecognizerPort(
                        neuralRunner = asrRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                    )

                val partials = mutableListOf<String>()
                val deferred =
                    async {
                        composite.listenOnce(
                            languageTag = "vi-VN",
                            onPartial = { partials.add(it) },
                        )
                    }
                delay(25)
                composite.stopListening()
                val outcome = deferred.await()

                val transcript = assertIs<SpeechRecognitionResult.Transcript>(outcome)
                assertEquals("xin chào", transcript.text)
                assertEquals(listOf("xin chào"), partials)
                assertEquals(0, osFallback.listenCount.get())
                assertEquals(1, fakeEngine.createdCount.get())
                assertEquals(
                    1,
                    fakeEngine.closedCount.get(),
                    "<= 6 GB RAM device must evict ONNX ASR session immediately after turn",
                )

                // Gemma 4 active on <= 6 GB RAM -> falls back directly to OS ASR without opening ONNX or mic
                gate.onBeforeCoreInference()
                val gatedOutcome = composite.listenOnce(languageTag = "vi-VN")
                assertEquals(SpeechRecognitionResult.Transcript("os-fallback"), gatedOutcome)
                assertEquals(1, osFallback.listenCount.get())
                assertEquals(1, fakeEngine.createdCount.get())

                // Delete model file -> runner returns Unavailable -> instant OS ASR fallback without starting mic
                gate.onAfterCoreInference()
                assertTrue(File(packDir, "encoder.onnx").delete())
                val startsBefore = fakeCapture.startCount.get()
                val missingOutcome = composite.listenOnce(languageTag = "vi-VN")
                assertEquals(SpeechRecognitionResult.Transcript("os-fallback"), missingOutcome)
                assertEquals(startsBefore, fakeCapture.startCount.get())
                assertEquals(2, osFallback.listenCount.get())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `onnx ASR runner caches on high RAM, evicts on Gemma 4 start, and cancels cleanly`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-asr-highram").toFile()
            try {
                File(packDir, "manifest.json").writeText(
                    """
                    {
                      "packId": "${ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID}",
                      "role": "asr",
                      "architecture": "whisper",
                      "sampleRateHz": 16000,
                      "models": ["whisper.onnx"],
                      "tokensFile": "tokens.txt"
                    }
                    """.trimIndent(),
                )
                File(packDir, "whisper.onnx").writeBytes(byteArrayOf(0x01, 0x02))
                File(packDir, "tokens.txt").writeText("<blk> 0\n▁coffee 1\n")

                val fakeEngine =
                    FakeOnnxSessionEngine(
                        floatOutput = OnnxFloatTensor(data = floatArrayOf(0.1f, 3.0f), shape = longArrayOf(1, 1, 2)),
                    )
                val fakeCapture = FakeAsrAudioCapturePort(pcmSamples = floatArrayOf(0.25f, -0.25f))
                val osFallback = FakeOsAsrPort(result = SpeechRecognitionResult.Transcript("os-fallback"))
                val gate = SpeechMemoryGate(isLowRamConstrained = { false })

                val asrRunner =
                    AndroidOnnxAsrRunner(
                        sessionEngine = fakeEngine,
                        audioCapture = fakeCapture,
                        shouldEvictAfterTurn = { false },
                    )
                val composite =
                    CompositeNeuralSpeechRecognizerPort(
                        neuralRunner = asrRunner,
                        fallbackPort = osFallback,
                        directoryLookup = { packId ->
                            if (packId == ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID) {
                                packDir.absolutePath
                            } else {
                                null
                            }
                        },
                        speechMemoryGate = gate,
                    )

                repeat(2) {
                    val job = async { composite.listenOnce("en-US") }
                    delay(20)
                    composite.stopListening()
                    assertEquals(SpeechRecognitionResult.Transcript("coffee"), job.await())
                }
                assertEquals(1, fakeEngine.createdCount.get(), "High RAM device should reuse cached ONNX ASR session")
                assertEquals(0, fakeEngine.closedCount.get())

                gate.onBeforeCoreInference()
                assertEquals(1, fakeEngine.closedCount.get(), "Gemma 4 gate must evict cached ASR session")
                gate.onAfterCoreInference()

                val cancelledJob = async { composite.listenOnce("en-US") }
                delay(20)
                composite.cancel()
                assertEquals(SpeechRecognitionResult.Cancelled, cancelledJob.await())
                assertEquals(1, fakeCapture.cancelCount.get())
                assertEquals(0, osFallback.listenCount.get())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `speech packs stay separate from onboarding core packs and notice has zero banned strings`() {
        val coreIds = ModelPackCatalog.v1ProductionDescriptors().map { it.id }.toSet()
        val speechIds = ModelPackCatalog.speechPackDescriptors().map { it.id }.toSet()
        assertEquals(4, speechIds.size)
        assertTrue(coreIds.intersect(speechIds).isEmpty(), "Onboarding core packs must never mix speech packs")

        val noticeFile = File("src/main/assets/THIRD_PARTY_NOTICE.txt")
        assertTrue(noticeFile.isFile, "Expected Android THIRD_PARTY_NOTICE.txt at ${noticeFile.absolutePath}")
        val noticeText = noticeFile.readText(Charsets.UTF_8)
        assertTrue(noticeText.contains("com.microsoft.onnxruntime:onnxruntime-android"))
        assertTrue(noticeText.contains("Supertone/supertonic-3"))
        assertTrue(noticeText.contains("VieNeu-TTS v3-Nano"))
        assertTrue(noticeText.contains("sherpa-onnx-zipformer-vi-30M-int8"))
        assertTrue(noticeText.contains("Whisper-base INT8"))
        val bannedGplFrontend = listOf("es", "peak").joinToString("")
        assertFalse(noticeText.lowercase(Locale.US).contains(bannedGplFrontend))
    }
}

private class FakeOnnxSessionEngine(
    private val floatOutput: OnnxFloatTensor = OnnxFloatTensor(floatArrayOf(0.1f, -0.1f), longArrayOf(1, 2)),
    private val shouldThrowOnCreate: Boolean = false,
) : OnnxSessionEngine {
    val createdCount = AtomicInteger(0)
    val closedCount = AtomicInteger(0)

    override fun createSession(modelFile: File): OnnxSessionHandle {
        createdCount.incrementAndGet()
        if (shouldThrowOnCreate) {
            throw RuntimeException("Simulated ORT load failure for ${modelFile.name}")
        }
        return object : OnnxSessionHandle {
            override val modelPath: String = modelFile.absolutePath
            override val inputNames: Set<String> = setOf("input_ids", "audio", "speech_rate")
            override val outputNames: Set<String> = setOf("output")

            override fun runFloatInference(inputs: Map<String, OnnxFloatTensor>): Map<String, OnnxFloatTensor> =
                mapOf("output" to floatOutput)

            override fun runInt64Inference(
                int64Inputs: Map<String, OnnxInt64Tensor>,
                floatInputs: Map<String, OnnxFloatTensor>,
            ): Map<String, OnnxFloatTensor> = mapOf("audio" to floatOutput)

            override fun close() {
                closedCount.incrementAndGet()
            }
        }
    }

    override fun close() = Unit
}

private class FakePcmAudioPlayer : PcmAudioPlayer {
    val playedClips = mutableListOf<Pair<FloatArray, Int>>()
    val stopCount = AtomicInteger(0)

    override fun play(
        samples: FloatArray,
        sampleRateHz: Int,
    ): Boolean {
        playedClips.add(samples.copyOf() to sampleRateHz)
        return true
    }

    override fun stop() {
        stopCount.incrementAndGet()
    }
}

private class FakeOsTtsPort : TextToSpeechPort {
    val spokenTexts = mutableListOf<String>()

    override fun hasVoiceFor(language: LanguageCode): Boolean = true

    override suspend fun speak(
        text: String,
        language: LanguageCode,
        speechRate: Float,
        voiceId: String?,
    ) {
        spokenTexts.add(text)
    }

    override fun stop() = Unit
}

private class FakeAsrAudioCapturePort(
    private val pcmSamples: FloatArray,
) : AsrAudioCapturePort {
    val startCount = AtomicInteger(0)
    val cancelCount = AtomicInteger(0)

    override fun startCapture(onRmsChanged: (Float) -> Unit): Boolean {
        startCount.incrementAndGet()
        onRmsChanged(0.42f)
        return true
    }

    override fun stopAndReadPcmFloat(): FloatArray = pcmSamples.copyOf()

    override fun cancelCapture() {
        cancelCount.incrementAndGet()
    }
}

private class FakeOsAsrPort(
    private val result: SpeechRecognitionResult,
) : SpeechRecognizerPort {
    val listenCount = AtomicInteger(0)

    override fun isAvailable(language: LanguageCode): Boolean = true

    override suspend fun listenOnce(
        languageTag: String,
        onPartial: (String) -> Unit,
        onRmsChanged: (Float) -> Unit,
    ): SpeechRecognitionResult {
        listenCount.incrementAndGet()
        return result
    }

    override fun stopListening() = Unit

    override fun cancel() = Unit
}
