package com.wordway.android.platform

import com.wordway.shared.core.LanguageCode
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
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
            val manifestBytes =
                """{"pack_id":"tts-supertonic3-multilang-v1","onnx_files":["weights/acoustic.onnx"],"sample_rate_hz":24000}"""
                    .toByteArray()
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
    fun `onnx TTS runner caches 4 Supertonic sessions, runs 5 steps, plays 44kHz PCM, and evicts on Gemma 4`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-tts-pack").toFile()
            try {
                createFakeSupertonic3PackDir(packDir)

                val vectorStepCalls = AtomicInteger(0)
                val fakeEngine =
                    ScriptedOnnxSessionEngine { modelFile ->
                        when (modelFile.name) {
                            "duration_predictor.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("text_ids", "style_dp", "text_mask"),
                                    outputNames = setOf("duration"),
                                    onRun = { _, _, _ ->
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "duration" to OnnxFloatTensor(floatArrayOf(0.1f), longArrayOf(1L)),
                                                ),
                                        )
                                    },
                                )
                            "text_encoder.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("text_ids", "style_ttl", "text_mask"),
                                    outputNames = setOf("text_emb"),
                                    onRun = { _, int64Inputs, _ ->
                                        val seqLen = int64Inputs["text_ids"]?.shape?.lastOrNull() ?: 4L
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "text_emb" to
                                                        OnnxFloatTensor(
                                                            data = FloatArray((4 * seqLen).toInt()) { 0.25f },
                                                            shape = longArrayOf(1L, 4L, seqLen),
                                                        ),
                                                ),
                                        )
                                    },
                                )
                            "vector_estimator.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames =
                                        setOf(
                                            "noisy_latent",
                                            "text_emb",
                                            "style_ttl",
                                            "latent_mask",
                                            "text_mask",
                                            "current_step",
                                            "total_step",
                                        ),
                                    outputNames = setOf("denoised_latent"),
                                    onRun = { floatInputs, _, _ ->
                                        vectorStepCalls.incrementAndGet()
                                        val latent = requireNotNull(floatInputs["noisy_latent"])
                                        OnnxRunResult(floatOutputs = mapOf("denoised_latent" to latent))
                                    },
                                )
                            "vocoder.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("latent"),
                                    outputNames = setOf("wav_tts"),
                                    onRun = { _, _, _ ->
                                        val wav = FloatArray(6_000) { idx -> if (idx % 2 == 0) 0.2f else -0.2f }
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "wav_tts" to
                                                        OnnxFloatTensor(
                                                            data = wav,
                                                            shape = longArrayOf(1L, wav.size.toLong()),
                                                        ),
                                                ),
                                        )
                                    },
                                )
                            else -> error("Unexpected TTS model file ${modelFile.name}")
                        }
                    }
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

                composite.speak("Xin chao", LanguageCode.VI, 1.0f, null)
                composite.speak("Hello world", LanguageCode.EN, 1.25f, null)

                assertEquals(
                    4,
                    fakeEngine.createdCount.get(),
                    "4 Supertonic sessions should be cached across TTS calls",
                )
                assertEquals(
                    6,
                    vectorStepCalls.get(),
                    "Short utterances (<= 25 chars) use 3 adaptive diffusion steps each (2 x 3 = 6)",
                )
                assertEquals(2, fakePlayer.playedClips.size)
                assertEquals(44_100, fakePlayer.playedClips[0].second)
                assertEquals(4_410, fakePlayer.playedClips[0].first.size, "0.1s at 44.1kHz trimmed cleanly")
                assertEquals(3_528, fakePlayer.playedClips[1].first.size, "0.1s / 1.25x speed trimmed cleanly")
                assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastOnnxTtsFallbackReason.value)
                assertEquals(0, osFallback.spokenTexts.size)
                assertEquals(0, fakeEngine.closedCount.get())

                // Repeat tap on identical phrase hits PCM LRU cache -> 0 extra ONNX inference steps!
                val stepsBeforeCacheHit = vectorStepCalls.get()
                composite.speak("Xin chao", LanguageCode.VI, 1.0f, null)
                assertEquals(
                    stepsBeforeCacheHit,
                    vectorStepCalls.get(),
                    "Repeated utterance must hit PCM LRU cache without running ONNX synthesis",
                )
                assertEquals(3, fakePlayer.playedClips.size)

                // Longer sentence (> 25 chars) runs full 5 diffusion steps
                composite.speak("This is a longer example sentence for full synthesis.", LanguageCode.EN, 1.0f, null)
                assertEquals(
                    stepsBeforeCacheHit + 5,
                    vectorStepCalls.get(),
                    "Longer sentences (> 25 chars) must execute 5 diffusion steps",
                )

                // Chinese (ZH) is excluded from Supertonic 3 -> routes cleanly to OS TTS without invoking ONNX
                val callsBeforeZh = vectorStepCalls.get()
                composite.speak("你好", LanguageCode.ZH, 1.0f, null)
                assertEquals(listOf("你好"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastOnnxTtsFallbackReason.value)
                assertEquals(callsBeforeZh, vectorStepCalls.get())
                assertFailsWith<OnnxSpeechFallbackException> {
                    ttsRunner.speak(
                        pack =
                            ResolvedSpeechPack(
                                packId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                                directoryPath = packDir.absolutePath,
                            ),
                        text = "你好",
                        language = LanguageCode.ZH,
                        speechRate = 1.0f,
                        voiceId = null,
                    )
                }

                // Gemma 4 inference begins on <= 6 GB RAM device -> evict all 4 native OrtSessions immediately
                gate.onBeforeCoreInference()
                assertEquals(4, fakeEngine.closedCount.get(), "Gemma 4 gate must close all cached ONNX TTS sessions")

                // Mid-inference TTS routes directly to OS fallback without reopening ONNX sessions
                composite.speak("Tra da", LanguageCode.VI, 1.0f, null)
                assertEquals(listOf("你好", "Tra da"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNotNull(composite.lastOnnxTtsFallbackReason.value)
                assertEquals(4, fakeEngine.createdCount.get())

                // After Gemma 4 finishes -> ONNX reloads all 4 sessions cleanly
                gate.onAfterCoreInference()
                composite.speak("Banh mi", LanguageCode.VI, 1.0f, null)
                assertEquals(8, fakeEngine.createdCount.get())
                assertEquals(5, fakePlayer.playedClips.size)
                assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, composite.lastTtsEngineUsed.value)
                assertNull(composite.lastOnnxTtsFallbackReason.value)
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `onnx TTS runner propagates explicit fallback diagnostic when assets missing or OrtSession throws`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-tts-fallback").toFile()
            try {
                // Missing required Supertonic 3 multi-model assets
                File(packDir, "manifest.json").writeText(
                    """{"pack_id":"${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}","onnx_files":["onnx/vocoder.onnx"],"sample_rate_hz":44100}""",
                )
                val fakeEngine = ScriptedOnnxSessionEngine(shouldThrowOnCreate = true)
                val fakePlayer = FakePcmAudioPlayer()
                val osFallback = FakeOsTtsPort()
                val diagnostics = mutableListOf<String>()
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
                        onFallbackDiagnostic = { diagnostics += it },
                    )

                composite.speak("Bonjour", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour"), osFallback.spokenTexts)
                assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, composite.lastTtsEngineUsed.value)
                assertNotNull(composite.lastOnnxTtsFallbackReason.value)
                assertEquals(
                    0,
                    fakeEngine.createdCount.get(),
                    "Missing Supertonic 3 files must fail fast before OrtSession creation",
                )

                // Complete 4-model pack present, but OrtSession throws -> explicit error captured & falls back
                createFakeSupertonic3PackDir(packDir)
                assertTrue(
                    ttsRunner.supportsPack(
                        ResolvedSpeechPack(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, packDir.absolutePath),
                    ),
                )
                composite.speak("Merci", LanguageCode.FR, 1.0f, null)
                assertEquals(listOf("Bonjour", "Merci"), osFallback.spokenTexts)
                assertEquals(0, fakePlayer.playedClips.size)
                assertTrue(
                    composite.lastOnnxTtsFallbackReason.value
                        .orEmpty()
                        .contains("Simulated ORT load failure"),
                    "Exact OrtException diagnostic must propagate without silent swallow",
                )
                assertTrue(diagnostics.isNotEmpty())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `onnx ASR Zipformer RNN-T auto-endpoints via VAD, evicts on low RAM, and falls back when gated`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-asr-zipformer").toFile()
            try {
                File(packDir, "manifest.json").writeText(
                    """
                    {
                      "pack_id": "${ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID}",
                      "onnx_files": [
                        "encoder-epoch-12-avg-8.int8.onnx",
                        "decoder-epoch-12-avg-8.onnx",
                        "joiner-epoch-12-avg-8.int8.onnx"
                      ],
                      "sample_rate_hz": 16000,
                      "tokens_file": "tokens.txt"
                    }
                    """.trimIndent(),
                )
                File(packDir, "encoder-epoch-12-avg-8.int8.onnx").writeBytes(byteArrayOf(0x08, 0x02, 0x10))
                File(packDir, "decoder-epoch-12-avg-8.onnx").writeBytes(byteArrayOf(0x08, 0x03, 0x10))
                File(packDir, "joiner-epoch-12-avg-8.int8.onnx").writeBytes(byteArrayOf(0x08, 0x04, 0x10))
                File(packDir, "tokens.txt").writeText("<blk> 0\n▁xin 1\n▁chào 2\n")

                val joinerCall = AtomicInteger(0)
                val fakeEngine =
                    ScriptedOnnxSessionEngine { modelFile ->
                        when (modelFile.name) {
                            "encoder-epoch-12-avg-8.int8.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("x", "x_lens"),
                                    outputNames = setOf("encoder_out", "encoder_out_lens"),
                                    onRun = { _, _, _ ->
                                        // 2 output frames x dim 4
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "encoder_out" to
                                                        OnnxFloatTensor(
                                                            data = FloatArray(8) { 0.5f },
                                                            shape = longArrayOf(1L, 2L, 4L),
                                                        ),
                                                ),
                                            int64Outputs =
                                                mapOf(
                                                    "encoder_out_lens" to
                                                        OnnxInt64Tensor(longArrayOf(2L), longArrayOf(1L)),
                                                ),
                                        )
                                    },
                                )
                            "decoder-epoch-12-avg-8.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("y"),
                                    outputNames = setOf("decoder_out"),
                                    inputSpecs =
                                        mapOf(
                                            "y" to OnnxTensorSpec(longArrayOf(1L, 2L), OnnxTensorType.INT64),
                                        ),
                                    onRun = { _, _, _ ->
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "decoder_out" to
                                                        OnnxFloatTensor(FloatArray(4) { 0.3f }, longArrayOf(1L, 4L)),
                                                ),
                                        )
                                    },
                                )
                            "joiner-epoch-12-avg-8.int8.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("encoder_out", "decoder_out"),
                                    outputNames = setOf("logit"),
                                    onRun = { _, _, _ ->
                                        // Modified RNN-T: strictly 1 joiner evaluation per frame!
                                        // Frame 0: emit 1 ("▁xin"), Frame 1: emit 2 ("▁chào")
                                        val logits =
                                            when (joinerCall.getAndIncrement()) {
                                                0 -> floatArrayOf(0.1f, 5.0f, 0.2f)
                                                1 -> floatArrayOf(0.1f, 0.2f, 5.5f)
                                                else -> floatArrayOf(5.0f, 0.1f, 0.2f)
                                            }
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf("logit" to OnnxFloatTensor(logits, longArrayOf(1L, 3L))),
                                        )
                                    },
                                )
                            else -> error("Unexpected Zipformer model ${modelFile.name}")
                        }
                    }
                val fakeCapture =
                    FakeAsrAudioCapturePort(
                        pcmSamples = FloatArray(3_200) { idx -> if (idx % 2 == 0) 0.2f else -0.2f },
                        autoTriggerEndpoint = true,
                    )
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
                // Completes automatically via VAD endpoint callback without manual stopListening()!
                val outcome =
                    composite.listenOnce(
                        languageTag = "vi-VN",
                        onPartial = { partials.add(it) },
                    )

                val transcript = assertIs<SpeechRecognitionResult.Transcript>(outcome)
                assertEquals("xin chào", transcript.text)
                assertEquals(2, joinerCall.get(), "Modified RNN-T evaluates joiner strictly once per frame")
                assertEquals(listOf("xin chào"), partials)
                assertEquals(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID, composite.lastAsrEngineUsed.value)
                assertNull(composite.lastOnnxAsrFallbackReason.value)
                assertEquals(0, osFallback.listenCount.get())
                assertEquals(3, fakeEngine.createdCount.get())
                assertEquals(
                    3,
                    fakeEngine.closedCount.get(),
                    "<= 6 GB RAM device must evict all 3 Zipformer ONNX sessions immediately after turn",
                )

                // Gemma 4 active on <= 6 GB RAM -> falls back directly to OS ASR without opening ONNX or mic
                gate.onBeforeCoreInference()
                val gatedOutcome = composite.listenOnce(languageTag = "vi-VN")
                assertEquals(SpeechRecognitionResult.Transcript("os-fallback"), gatedOutcome)
                assertEquals(1, osFallback.listenCount.get())
                assertEquals(3, fakeEngine.createdCount.get())
                assertNotNull(composite.lastOnnxAsrFallbackReason.value)

                // Delete encoder model -> runner returns Unavailable -> instant OS ASR fallback without starting mic
                gate.onAfterCoreInference()
                assertTrue(File(packDir, "encoder-epoch-12-avg-8.int8.onnx").delete())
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
    fun `onnx ASR Whisper KV-cache caches on high RAM, evicts on Gemma 4 start, and cancels cleanly`() =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-onnx-asr-whisper").toFile()
            try {
                File(packDir, "manifest.json").writeText(
                    """
                    {
                      "pack_id": "${ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID}",
                      "onnx_files": ["base-encoder.int8.onnx", "base-decoder.int8.onnx"],
                      "sample_rate_hz": 16000,
                      "tokens_file": "base-tokens.txt"
                    }
                    """.trimIndent(),
                )
                File(packDir, "base-encoder.int8.onnx").writeBytes(byteArrayOf(0x01, 0x02))
                File(packDir, "base-decoder.int8.onnx").writeBytes(byteArrayOf(0x03, 0x04))
                // Base64(" coffee") = "IGNvZmZlZQ=="
                File(packDir, "base-tokens.txt").writeText("IGNvZmZlZQ== 1\n")

                val decoderStep = AtomicInteger(0)
                val fakeEngine =
                    ScriptedOnnxSessionEngine { modelFile ->
                        when (modelFile.name) {
                            "base-encoder.int8.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("mel"),
                                    outputNames = setOf("n_layer_cross_k", "n_layer_cross_v"),
                                    customMetadata =
                                        mapOf(
                                            "n_text_layer" to "1",
                                            "n_text_ctx" to "8",
                                            "n_text_state" to "4",
                                            "sot" to "3",
                                            "eot" to "2",
                                            "transcribe" to "5",
                                            "no_timestamps" to "6",
                                            "all_language_codes" to "en,vi",
                                            "all_language_tokens" to "4,7",
                                        ),
                                    onRun = { _, _, _ ->
                                        val cross = OnnxFloatTensor(FloatArray(4), longArrayOf(1L, 1L, 1L, 4L))
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "n_layer_cross_k" to cross,
                                                    "n_layer_cross_v" to cross,
                                                ),
                                        )
                                    },
                                )
                            "base-decoder.int8.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames =
                                        setOf(
                                            "tokens",
                                            "in_n_layer_self_k_cache",
                                            "in_n_layer_self_v_cache",
                                            "n_layer_cross_k",
                                            "n_layer_cross_v",
                                            "offset",
                                        ),
                                    outputNames =
                                        setOf(
                                            "logits",
                                            "out_n_layer_self_k_cache",
                                            "out_n_layer_self_v_cache",
                                        ),
                                    onRun = { floatInputs, int64Inputs, _ ->
                                        val tokens = requireNotNull(int64Inputs["tokens"])
                                        val seqLen = tokens.shape[1].toInt()
                                        val vocab = 8
                                        val logits = FloatArray(seqLen * vocab) { -1f }
                                        val step = decoderStep.getAndIncrement() % 2
                                        val targetToken = if (step == 0) 1 else 2 // 1=" coffee", 2=eot
                                        logits[(seqLen - 1) * vocab + targetToken] = 9.0f
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "logits" to
                                                        OnnxFloatTensor(
                                                            data = logits,
                                                            shape = longArrayOf(1L, seqLen.toLong(), vocab.toLong()),
                                                        ),
                                                    "out_n_layer_self_k_cache" to
                                                        requireNotNull(floatInputs["in_n_layer_self_k_cache"]),
                                                    "out_n_layer_self_v_cache" to
                                                        requireNotNull(floatInputs["in_n_layer_self_v_cache"]),
                                                ),
                                        )
                                    },
                                )
                            else -> error("Unexpected Whisper model ${modelFile.name}")
                        }
                    }
                val fakeCapture = FakeAsrAudioCapturePort(pcmSamples = FloatArray(1_600) { 0.1f })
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
                assertEquals(
                    2,
                    fakeEngine.createdCount.get(),
                    "High RAM device should reuse cached Whisper encoder+decoder",
                )
                assertEquals(0, fakeEngine.closedCount.get())

                gate.onBeforeCoreInference()
                assertEquals(
                    0,
                    fakeEngine.closedCount.get(),
                    "High RAM (> 6 GB) device must retain cached ONNX sessions across core inference turns",
                )
                gate.onAfterCoreInference()

                gate.evictAll()
                assertEquals(
                    2,
                    fakeEngine.closedCount.get(),
                    "Explicit evictAll() (e.g. Android onTrimMemory) must evict cached Whisper sessions",
                )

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
        assertEquals(3, speechIds.size)
        assertTrue(coreIds.intersect(speechIds).isEmpty(), "Onboarding core packs must never mix speech packs")

        val noticeFile = File("src/main/assets/THIRD_PARTY_NOTICE.txt")
        assertTrue(noticeFile.isFile, "Expected Android THIRD_PARTY_NOTICE.txt at ${noticeFile.absolutePath}")
        val noticeText = noticeFile.readText(Charsets.UTF_8)
        assertTrue(noticeText.contains("com.microsoft.onnxruntime:onnxruntime-android"))
        assertTrue(noticeText.contains("Supertone/supertonic-3"))
        val retiredTtsName = listOf("Vie", "Neu").joinToString("")
        assertFalse(noticeText.contains(retiredTtsName), "Retired TTS pack must not appear in Android notice")
        assertTrue(noticeText.contains("sherpa-onnx-zipformer-vi-30M-int8"))
        assertTrue(noticeText.contains("Whisper-base INT8"))
        val bannedGplFrontend = listOf("es", "peak").joinToString("")
        assertFalse(noticeText.lowercase(Locale.US).contains(bannedGplFrontend))
    }

    @Test
    fun `Android manifest loader parses shared canonical snake_case fixture and rejects camelCase`() {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (!current.resolve("contracts/fixtures/onnx-speech-manifest.json").exists()) {
            current = current.parent
                ?: error("Could not locate contracts/fixtures/onnx-speech-manifest.json")
        }
        val fixtureJson = current.resolve("contracts/fixtures/onnx-speech-manifest.json").readText()
        val packDir = Files.createTempDirectory("wordway-shared-manifest").toFile()
        try {
            File(packDir, "weights").mkdirs()
            File(packDir, "weights/acoustic.onnx").writeBytes(byteArrayOf(1, 2, 3))
            File(packDir, "weights/vocoder.onnx").writeBytes(byteArrayOf(4, 5, 6))
            File(packDir, "tokens.txt").writeText("a 1\n")
            File(packDir, "manifest.json").writeText(fixtureJson)

            val resolved =
                assertNotNull(
                    OnnxSpeechManifestLoader.loadAndValidate(
                        packDirectory = packDir,
                        expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    ),
                )
            assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, resolved.manifest.packId)
            assertEquals(24_000, resolved.manifest.sampleRateHz)
            assertEquals(2, resolved.modelFiles.size)
            assertEquals("acoustic.onnx", resolved.primaryModelFile.name)
            assertEquals("tokens.txt", resolved.tokensFile?.name)

            // Rejects mismatched expectedPackId and legacy camelCase manifest
            assertNull(
                OnnxSpeechManifestLoader.loadAndValidate(
                    packDirectory = packDir,
                    expectedPackId = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ),
            )
            File(packDir, "manifest.json").writeText(
                """{"packId":"tts-supertonic3-multilang-v1","models":["weights/acoustic.onnx"],"sampleRateHz":24000}""",
            )
            assertNull(
                OnnxSpeechManifestLoader.loadAndValidate(
                    packDirectory = packDir,
                    expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
            )
        } finally {
            packDir.deleteRecursively()
        }
    }

    @Test
    fun `dot-prefixed marker smuggle and ZIP-bomb overflow fail closed and clean staging dir`() {
        val tempDir = Files.createTempDirectory("wordway-zip-security").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)

            // 1. "./.wordway-verified-sha256" marker smuggle rejected by canonical name check
            val smuggleZip =
                buildZipBytes(
                    linkedMapOf(
                        "./${ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE}" to "a".repeat(64).toByteArray(),
                        "model.onnx" to byteArrayOf(1, 2, 3),
                    ),
                )
            val smuggleDesc =
                archiveSpeechDescriptor(
                    id = "marker-smuggle-pack",
                    checksumSha256 = computeSha256(smuggleZip),
                    sizeBytes = smuggleZip.size.toLong(),
                )
            storage.openPartWriter(smuggleDesc, 0L).use { it.write(smuggleZip, 0, smuggleZip.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(smuggleDesc)
            }
            assertFalse(File(tempDir, smuggleDesc.localFileName).exists())
            assertFalse(File(tempDir, "${smuggleDesc.localFileName}.extracting").exists())

            // 2. ZIP-bomb exceeding 64 MiB default safety limit fails closed incrementally
            val bombBytes =
                ByteArrayOutputStream()
                    .also { baos ->
                        ZipOutputStream(baos).use { zos ->
                            zos.putNextEntry(ZipEntry("bomb.onnx"))
                            val zeroChunk = ByteArray(1024 * 1024)
                            // 66 MiB uncompressed zeros (~66 KiB compressed) exceeds 64 MiB limit
                            repeat(66) { zos.write(zeroChunk) }
                            zos.closeEntry()
                        }
                    }.toByteArray()
            val bombDesc =
                archiveSpeechDescriptor(
                    id = "zip-bomb-pack",
                    checksumSha256 = computeSha256(bombBytes),
                    sizeBytes = bombBytes.size.toLong(),
                )
            storage.openPartWriter(bombDesc, 0L).use { it.write(bombBytes, 0, bombBytes.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(bombDesc)
            }
            assertFalse(File(tempDir, bombDesc.localFileName).exists())
            assertFalse(File(tempDir, "${bombDesc.localFileName}.extracting").exists())

            // 3. Entry-count bomb (> 512 entries) fails closed before extraction
            val manyEntries = LinkedHashMap<String, ByteArray>(520)
            for (idx in 0 until 515) {
                manyEntries["entry_$idx.txt"] = byteArrayOf(1)
            }
            val manyEntriesZip = buildZipBytes(manyEntries)
            val manyDesc =
                archiveSpeechDescriptor(
                    id = "zip-entries-pack",
                    checksumSha256 = computeSha256(manyEntriesZip),
                    sizeBytes = manyEntriesZip.size.toLong(),
                )
            storage.openPartWriter(manyDesc, 0L).use { it.write(manyEntriesZip, 0, manyEntriesZip.size) }
            assertFailsWith<SecurityException> {
                storage.atomicCommitPart(manyDesc)
            }
            assertFalse(File(tempDir, manyDesc.localFileName).exists())
            assertFalse(File(tempDir, "${manyDesc.localFileName}.extracting").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `concurrent ONNX session run vs evict never overlaps close with active inference`() {
        val packDir = Files.createTempDirectory("wordway-onnx-concurrency").toFile()
        try {
            val modelFile = File(packDir, "model.onnx").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            val runEntered = CountDownLatch(1)
            val allowRunFinish = CountDownLatch(1)
            val inRun = AtomicBoolean(false)
            val closed = AtomicBoolean(false)
            val overlapDetected = AtomicBoolean(false)
            val runAfterCloseDetected = AtomicBoolean(false)

            val racingEngine =
                object : OnnxSessionEngine {
                    override fun createSession(modelFile: File): OnnxSessionHandle =
                        object : OnnxSessionHandle {
                            override val modelPath: String = modelFile.absolutePath
                            override val inputNames: Set<String> = setOf("input_ids")
                            override val outputNames: Set<String> = setOf("audio")

                            override fun runInference(
                                floatInputs: Map<String, OnnxFloatTensor>,
                                int64Inputs: Map<String, OnnxInt64Tensor>,
                                int32Inputs: Map<String, OnnxInt32Tensor>,
                            ): OnnxRunResult {
                                if (closed.get()) {
                                    runAfterCloseDetected.set(true)
                                }
                                inRun.set(true)
                                runEntered.countDown()
                                try {
                                    allowRunFinish.await(2, TimeUnit.SECONDS)
                                } finally {
                                    inRun.set(false)
                                }
                                return OnnxRunResult(
                                    floatOutputs =
                                        mapOf(
                                            "audio" to OnnxFloatTensor(floatArrayOf(0.1f), longArrayOf(1)),
                                        ),
                                )
                            }

                            override fun close() {
                                if (inRun.get()) {
                                    overlapDetected.set(true)
                                }
                                closed.set(true)
                            }
                        }

                    override fun close() = Unit
                }

            val cache = OnnxSessionCache(racingEngine)
            val handle = cache.getOrLoad(modelFile)

            val runDone = CountDownLatch(1)
            val runThread =
                Thread {
                    handle.runInference(
                        int64Inputs = mapOf("input_ids" to OnnxInt64Tensor(longArrayOf(65L), longArrayOf(1, 1))),
                    )
                    runDone.countDown()
                }
            runThread.start()
            assertTrue(runEntered.await(2, TimeUnit.SECONDS))

            val evictDone = CountDownLatch(1)
            val evictThread =
                Thread {
                    cache.evictAll()
                    evictDone.countDown()
                }
            evictThread.start()

            // Give evict thread time to reach the handle lock — it MUST block until run finishes!
            Thread.sleep(40)
            assertFalse(closed.get(), "Session close must wait for active run() to finish")
            allowRunFinish.countDown()

            assertTrue(runDone.await(2, TimeUnit.SECONDS))
            assertTrue(evictDone.await(2, TimeUnit.SECONDS))
            assertTrue(closed.get())
            assertFalse(overlapDetected.get(), "close() must never overlap run()")
            assertFalse(runAfterCloseDetected.get(), "run() must never execute after close()")

            // Subsequent run on evicted handle fails closed without touching delegate
            assertFailsWith<IllegalStateException> {
                handle.runInference(
                    int64Inputs = mapOf("input_ids" to OnnxInt64Tensor(longArrayOf(65L), longArrayOf(1, 1))),
                )
            }
            assertFalse(runAfterCloseDetected.get())
        } finally {
            packDir.deleteRecursively()
        }
    }

    @Test
    fun `awaitAudioTrackPlaybackDrain waits for full frame playback respects stop and enforces bounded timeout`() {
        // 1. Polls in 15ms steps until playbackHeadPosition reaches totalFrames (no premature truncation)
        var clockMs = 1_000L
        val headSequence = ArrayDeque(listOf(0, 800, 1_600, 2_400))
        val sleptSteps = mutableListOf<Long>()
        val drained =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 2_400,
                sampleRateHz = 24_000,
                isStopped = { false },
                readPlaybackHeadFrames = { headSequence.removeFirstOrNull() ?: 2_400 },
                nowMs = { clockMs },
                sleepMs = { step ->
                    sleptSteps.add(step)
                    clockMs += step
                },
            )
        assertTrue(drained)
        assertEquals(listOf(15L, 15L, 15L), sleptSteps)

        // 2. Exits immediately when stopRequested flips true mid-playback
        var stopRequested = false
        var stopPolls = 0
        val stoppedEarly =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 4_800,
                sampleRateHz = 24_000,
                isStopped = { stopRequested },
                readPlaybackHeadFrames = {
                    stopPolls += 1
                    if (stopPolls >= 2) stopRequested = true
                    100
                },
                nowMs = { clockMs },
                sleepMs = { step -> clockMs += step },
            )
        assertFalse(stoppedEarly)
        assertEquals(2, stopPolls)

        // 3. Stalled playback head exits cleanly once durationMs + 500ms timeout expires
        var stalledClockMs = 10_000L
        val timedOut =
            awaitAudioTrackPlaybackDrain(
                totalFrames = 2_400, // 100ms duration + 500ms grace = 600ms timeout
                sampleRateHz = 24_000,
                isStopped = { false },
                readPlaybackHeadFrames = { 0 },
                nowMs = { stalledClockMs },
                sleepMs = { step -> stalledClockMs += step },
            )
        assertFalse(timedOut)
        assertEquals(10_600L, stalledClockMs)
    }

    @Test
    fun `multi-file manifest handles staged resume, SHA-256, scan sum, commit, and path defense`() {
        val tempDir = Files.createTempDirectory("wordway-multifile-storage").toFile()
        try {
            val storage = AndroidModelPackStorageAdapter(storageDir = tempDir)
            val encoderBytes = "encoder-onnx-weights-0123456789".toByteArray()
            val tokensBytes = "<blk> 0\nhello 1\n".toByteArray()
            val encoderSha = computeSha256(encoderBytes)
            val tokensSha = computeSha256(tokensBytes)
            val bundleSha = computeSha256(encoderBytes + tokensBytes)
            val totalBytes = (encoderBytes.size + tokensBytes.size).toLong()

            val manifest =
                OnnxSpeechPackManifest(
                    packId = "asr-multifile-test-v1",
                    onnxFiles = listOf("onnx/encoder.int8.onnx"),
                    sampleRateHz = 16_000,
                    tokensFile = "tokens.txt",
                    entryModel = "onnx/encoder.int8.onnx",
                )
            val descriptor =
                ModelPackDescriptor(
                    id = "asr-multifile-test-v1",
                    tier = ModelPackTier.TARGET_LANGUAGE,
                    targetLanguage = null,
                    displayName = "Multi-file ASR Test",
                    version = "1.0.0",
                    sizeBytes = totalBytes,
                    checksumSha256 = bundleSha,
                    fileName = "asr-multifile-test-v1",
                    localFileName = "asr-multifile-test-v1",
                    downloadUrl = "https://huggingface.co/example/resolve/main/onnx/encoder.int8.onnx",
                    licenseSpdx = "Apache-2.0",
                    requiresCustomMirror = false,
                    packRole = ModelPackRole.SPEECH_ASR,
                    archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                    extractedSizeBytes = totalBytes,
                    supportedLanguages = setOf(LanguageCode.VI),
                    remoteFiles =
                        listOf(
                            ModelPackRemoteFile(
                                relativePath = "onnx/encoder.int8.onnx",
                                downloadUrl = "https://huggingface.co/example/resolve/main/onnx/encoder.int8.onnx",
                                sizeBytes = encoderBytes.size.toLong(),
                                checksumSha256 = encoderSha,
                            ),
                            ModelPackRemoteFile(
                                relativePath = "tokens.txt",
                                downloadUrl = "https://huggingface.co/example/resolve/main/tokens.txt",
                                sizeBytes = tokensBytes.size.toLong(),
                                checksumSha256 = tokensSha,
                            ),
                        ),
                    speechManifest = manifest,
                )

            // 1. Path-traversal & reserved-file rejections fail closed
            val unsafePaths =
                listOf(
                    "",
                    "   ",
                    "/etc/passwd",
                    "../evil.onnx",
                    "onnx/../../evil.onnx",
                    "onnx\\encoder.onnx",
                    "C:encoder.onnx",
                    "onnx/./encoder.onnx",
                    "onnx/\u0000bad.onnx",
                    ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE,
                    "onnx/${ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE}",
                    OnnxSpeechPackManifest.MANIFEST_FILE_NAME,
                    "sub/${OnnxSpeechPackManifest.MANIFEST_FILE_NAME}",
                )
            for (badPath in unsafePaths) {
                assertFailsWith<SecurityException>("Expected SecurityException for '$badPath'") {
                    storage.openStagedFileWriter(descriptor, badPath, 0L)
                }
                assertFailsWith<SecurityException>("Expected SecurityException on stagedFileSize('$badPath')") {
                    storage.stagedFileSize(descriptor, badPath)
                }
                assertFailsWith<SecurityException>(
                    "Expected SecurityException on computeStagedFileSha256Hex('$badPath')",
                ) {
                    storage.computeStagedFileSha256Hex(descriptor, badPath)
                }
            }

            // 2. Partial write + Range resume at startOffset + scanFiles summation
            val half = encoderBytes.size / 2
            storage.openStagedFileWriter(descriptor, "onnx/encoder.int8.onnx", startOffset = 0L).use { writer ->
                writer.write(encoderBytes, 0, half)
                writer.sync()
            }
            assertEquals(half.toLong(), storage.stagedFileSize(descriptor, "onnx/encoder.int8.onnx"))
            assertEquals(half.toLong(), storage.partFileSize(descriptor))
            val partialScan = storage.scanFiles(listOf(descriptor))
            assertTrue(partialScan.installedPackIds.isEmpty())
            assertEquals(mapOf(descriptor.id to half.toLong()), partialScan.partialBytesByPackId)

            // Resume remaining bytes of encoder.int8.onnx
            storage
                .openStagedFileWriter(
                    descriptor = descriptor,
                    relativePath = "onnx/encoder.int8.onnx",
                    startOffset = half.toLong(),
                ).use { writer ->
                    writer.write(encoderBytes, half, encoderBytes.size - half)
                    writer.sync()
                }
            assertEquals(encoderBytes.size.toLong(), storage.stagedFileSize(descriptor, "onnx/encoder.int8.onnx"))
            assertEquals(encoderSha, storage.computeStagedFileSha256Hex(descriptor, "onnx/encoder.int8.onnx"))

            // Cancellation check returns null without throwing
            val cancelled = TransferCancellationToken().apply { cancel() }
            assertNull(storage.computeStagedFileSha256Hex(descriptor, "onnx/encoder.int8.onnx", cancelled))

            // Committing before all remoteFiles exist fails closed without leaving marker/manifest behind
            assertFailsWith<Exception> {
                storage.atomicCommitStagedDirectory(
                    descriptor = descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = bundleSha,
                )
            }
            assertNull(storage.installedDirectoryPath(descriptor))
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging/manifest.json").exists())

            // Stage second file, verify total partial scan matches exact sum
            storage.openStagedFileWriter(descriptor, "tokens.txt", startOffset = 0L).use { writer ->
                writer.write(tokensBytes, 0, tokensBytes.size)
                writer.sync()
            }
            assertEquals(tokensSha, storage.computeStagedFileSha256Hex(descriptor, "tokens.txt"))
            assertEquals(totalBytes, storage.partFileSize(descriptor))
            assertEquals(mapOf(descriptor.id to totalBytes), storage.scanFiles(listOf(descriptor)).partialBytesByPackId)

            // 3. Atomic commit publishes directory with manifest.json + .wordway-verified-sha256
            val committedPath =
                storage.atomicCommitStagedDirectory(
                    descriptor = descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = bundleSha,
                )
            val installedDir = File(tempDir, descriptor.localFileName)
            assertEquals(installedDir.absolutePath, committedPath)
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(descriptor))
            assertEquals(installedDir.absolutePath, storage.installedFilePath(descriptor))
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging").exists())
            assertContentEquals(encoderBytes, File(installedDir, "onnx/encoder.int8.onnx").readBytes())
            assertContentEquals(tokensBytes, File(installedDir, "tokens.txt").readBytes())
            assertEquals(bundleSha, storage.computeSha256Hex(descriptor, fromPartFile = false))

            val installedScan = storage.scanFiles(listOf(descriptor))
            assertEquals(setOf(descriptor.id), installedScan.installedPackIds)
            assertTrue(installedScan.partialBytesByPackId.isEmpty())

            val parsedManifest =
                assertNotNull(
                    OnnxSpeechManifestLoader.loadAndValidate(
                        packDirectory = installedDir,
                        expectedPackId = descriptor.id,
                    ),
                )
            assertEquals(16_000, parsedManifest.manifest.sampleRateHz)

            // 3b. Failed commit during upgrade preserves previously installed v1 directory intact
            val v2EncoderBytes = "encoder-onnx-weights-v2-upgraded".toByteArray()
            val v2TokensBytes = "<blk> 0\nbonjour 1\n".toByteArray()
            val v2BundleSha = computeSha256(v2EncoderBytes + v2TokensBytes)
            val v2Descriptor =
                descriptor.copy(
                    version = "2.0.0",
                    sizeBytes = (v2EncoderBytes.size + v2TokensBytes.size).toLong(),
                    checksumSha256 = v2BundleSha,
                    remoteFiles =
                        listOf(
                            ModelPackRemoteFile(
                                relativePath = "onnx/encoder.int8.onnx",
                                downloadUrl = "https://huggingface.co/example/resolve/main/onnx/encoder.int8.onnx",
                                sizeBytes = v2EncoderBytes.size.toLong(),
                                checksumSha256 = computeSha256(v2EncoderBytes),
                            ),
                            ModelPackRemoteFile(
                                relativePath = "tokens.txt",
                                downloadUrl = "https://huggingface.co/example/resolve/main/tokens.txt",
                                sizeBytes = v2TokensBytes.size.toLong(),
                                checksumSha256 = computeSha256(v2TokensBytes),
                            ),
                        ),
                )
            storage.openStagedFileWriter(v2Descriptor, "onnx/encoder.int8.onnx", 0L).use { writer ->
                writer.write(v2EncoderBytes, 0, v2EncoderBytes.size)
            }
            // Missing tokens.txt -> fails closed while v1 installedDir remains valid
            assertFailsWith<Exception> {
                storage.atomicCommitStagedDirectory(
                    descriptor = v2Descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = v2BundleSha,
                )
            }
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(descriptor))
            assertContentEquals(encoderBytes, File(installedDir, "onnx/encoder.int8.onnx").readBytes())

            // Finish staging v2 -> atomic replacement upgrades cleanly without leftover .replacing/.staging dirs
            storage.openStagedFileWriter(v2Descriptor, "tokens.txt", 0L).use { writer ->
                writer.write(v2TokensBytes, 0, v2TokensBytes.size)
            }
            val upgradedPath =
                storage.atomicCommitStagedDirectory(
                    descriptor = v2Descriptor,
                    manifestJson = manifest.toJson(),
                    verifiedBundleSha256 = v2BundleSha,
                )
            assertEquals(installedDir.absolutePath, upgradedPath)
            assertEquals(installedDir.absolutePath, storage.installedDirectoryPath(v2Descriptor))
            assertContentEquals(v2EncoderBytes, File(installedDir, "onnx/encoder.int8.onnx").readBytes())
            assertFalse(File(tempDir, "${v2Descriptor.localFileName}.replacing").exists())
            assertFalse(File(tempDir, "${v2Descriptor.localFileName}.staging").exists())

            // 4. Missing manifest.json fails closed on installedDirectoryPath
            val manifestFile = File(installedDir, OnnxSpeechPackManifest.MANIFEST_FILE_NAME)
            assertTrue(manifestFile.delete())
            assertNull(storage.installedDirectoryPath(v2Descriptor))
            assertNull(storage.installedFilePath(v2Descriptor))

            // 5. deletePackFiles(deletePart = true) cleans .staging directory cleanly
            storage.openStagedFileWriter(descriptor, "tokens.txt", 0L).use { writer ->
                writer.write(tokensBytes, 0, tokensBytes.size)
            }
            assertTrue(File(tempDir, "${descriptor.localFileName}.staging").isDirectory)
            storage.deletePackFiles(descriptor, deleteInstalled = false, deletePart = true)
            assertFalse(File(tempDir, "${descriptor.localFileName}.staging").exists())
            assertTrue(installedDir.isDirectory)

            storage.deletePackFiles(descriptor, deleteInstalled = true, deletePart = true)
            assertFalse(installedDir.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `AndroidOnnxTtsRunner enforces latest-wins generation cancellation and prewarm cache`(): Unit =
        runBlocking {
            val packDir = Files.createTempDirectory("wordway-supertonic3-gen-cache-test").toFile()
            try {
                createFakeSupertonic3PackDir(packDir)
                val pack =
                    ResolvedSpeechPack(
                        packId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                        directoryPath = packDir.absolutePath,
                    )
                val firstSynthesisEntered = CountDownLatch(1)
                val releaseFirstSynthesis = CountDownLatch(1)
                val stopTargetEntered = CountDownLatch(1)
                val releaseStopTarget = CountDownLatch(1)
                val pauseNextVectorCall = AtomicBoolean(false)
                val vectorCalls = AtomicInteger(0)
                val fakeEngine =
                    ScriptedOnnxSessionEngine { modelFile ->
                        when (modelFile.name) {
                            "duration_predictor.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("text_ids", "style_dp", "text_mask"),
                                    outputNames = setOf("duration"),
                                    onRun = { _, int64Inputs, _ ->
                                        val tokenCount = requireNotNull(int64Inputs["text_ids"]).data.size
                                        // Encode distinct durations per word length so we can assert which clip played
                                        val durationSec = if (tokenCount > 15) 0.12f else 0.08f
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "duration" to
                                                        OnnxFloatTensor(
                                                            data = floatArrayOf(durationSec),
                                                            shape = longArrayOf(1L),
                                                        ),
                                                ),
                                        )
                                    },
                                )
                            "text_encoder.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("text_ids", "style_ttl", "text_mask"),
                                    outputNames = setOf("text_emb"),
                                    onRun = { _, int64Inputs, _ ->
                                        val seqLen = requireNotNull(int64Inputs["text_ids"]).shape[1]
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "text_emb" to
                                                        OnnxFloatTensor(
                                                            data = FloatArray((4 * seqLen).toInt()) { 0.2f },
                                                            shape = longArrayOf(1L, 4L, seqLen),
                                                        ),
                                                ),
                                        )
                                    },
                                )
                            "vector_estimator.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames =
                                        setOf(
                                            "noisy_latent",
                                            "text_emb",
                                            "style_ttl",
                                            "latent_mask",
                                            "text_mask",
                                            "current_step",
                                            "total_step",
                                        ),
                                    outputNames = setOf("denoised_latent"),
                                    onRun = { floatInputs, _, _ ->
                                        val callIndex = vectorCalls.incrementAndGet()
                                        if (callIndex == 1) {
                                            firstSynthesisEntered.countDown()
                                            releaseFirstSynthesis.await(5, TimeUnit.SECONDS)
                                        } else if (pauseNextVectorCall.compareAndSet(true, false)) {
                                            stopTargetEntered.countDown()
                                            releaseStopTarget.await(5, TimeUnit.SECONDS)
                                        }
                                        val latent = requireNotNull(floatInputs["noisy_latent"])
                                        OnnxRunResult(floatOutputs = mapOf("denoised_latent" to latent))
                                    },
                                )
                            "vocoder.onnx" ->
                                ScriptedSessionConfig(
                                    inputNames = setOf("latent"),
                                    outputNames = setOf("wav_tts"),
                                    onRun = { _, _, _ ->
                                        val wav = FloatArray(8_000) { 0.15f }
                                        OnnxRunResult(
                                            floatOutputs =
                                                mapOf(
                                                    "wav_tts" to
                                                        OnnxFloatTensor(
                                                            data = wav,
                                                            shape = longArrayOf(1L, wav.size.toLong()),
                                                        ),
                                                ),
                                        )
                                    },
                                )
                            else -> error("Unexpected model ${modelFile.name}")
                        }
                    }

                val fakePlayer = FakePcmAudioPlayer()
                val runner =
                    AndroidOnnxTtsRunner(
                        sessionEngine = fakeEngine,
                        audioPlayer = fakePlayer,
                    )

                // 1. Rapid 2nd speak supersedes 1st in-flight synthesis -> ONLY 2nd utterance plays
                val firstJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "First long phrase", LanguageCode.EN, 1.0f, null)
                    }
                assertTrue(firstSynthesisEntered.await(5, TimeUnit.SECONDS))
                val secondJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "Cat", LanguageCode.EN, 1.0f, null)
                    }
                delay(40)
                releaseFirstSynthesis.countDown()
                firstJob.await()
                secondJob.await()

                assertEquals(1, fakePlayer.playedClips.size, "Superseded 1st utterance must NOT play after 2nd speak")
                assertEquals((0.08f * 44_100f).toInt(), fakePlayer.playedClips[0].first.size)
                assertTrue(fakePlayer.stopCount.get() >= 2)

                // 2. Explicit stop() during synthesis prevents stale speak from resurrecting playback
                pauseNextVectorCall.set(true)
                val stoppedJob =
                    async(Dispatchers.Default) {
                        runner.speak(pack, "Tea time", LanguageCode.EN, 1.0f, null)
                    }
                assertTrue(stopTargetEntered.await(5, TimeUnit.SECONDS))
                runner.stop()
                releaseStopTarget.countDown()
                stoppedJob.await()
                assertEquals(
                    1,
                    fakePlayer.playedClips.size,
                    "Explicit stop() must block stale in-flight synthesis from playing audio",
                )

                // 3. prewarm() populates LRU PCM cache silently; repeat speak hits cache with 0 ONNX calls
                val callsBeforePrewarm = vectorCalls.get()
                runner.prewarm(pack, "Coffee", LanguageCode.EN, 1.0f, null)
                assertEquals(
                    1,
                    fakePlayer.playedClips.size,
                    "prewarm() must populate LRU PCM cache silently without calling audioPlayer",
                )
                assertTrue(vectorCalls.get() > callsBeforePrewarm)
                val callsAfterPrewarm = vectorCalls.get()

                runner.speak(pack, "Coffee", LanguageCode.EN, 1.0f, null)
                assertEquals(callsAfterPrewarm, vectorCalls.get(), "Prewarmed term must play directly from PCM cache")
                assertEquals(2, fakePlayer.playedClips.size)

                // 4. evictSessions() clears cached PCM entries & sessions
                assertTrue(runner.cachedPcmCount() >= 2)
                runner.evictSessions()
                assertEquals(0, runner.cachedPcmCount())
                assertEquals(4, fakeEngine.closedCount.get())
            } finally {
                packDir.deleteRecursively()
            }
        }

    @Test
    fun `TtsPcmLruCache evicts eldest entries when entry count or byte ceiling is exceeded`() {
        val cache = TtsPcmLruCache(maxEntries = 2, maxTotalBytes = 20L)
        val k1 = TtsCacheKey("p", "en", "", 100, "one")
        val k2 = TtsCacheKey("p", "en", "", 100, "two")
        val k3 = TtsCacheKey("p", "en", "", 100, "three")

        cache.put(k1, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes
        cache.put(k2, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes (total 16)
        // Touch k1 so k2 becomes eldest
        assertNotNull(cache.get(k1))
        cache.put(k3, CachedPcmAudio(ShortArray(4), 44_100)) // 8 bytes -> evicts k2

        assertEquals(2, cache.entryCount())
        assertEquals(16L, cache.totalBytesUsed())
        assertNotNull(cache.get(k1))
        assertNull(cache.get(k2))
        assertNotNull(cache.get(k3))

        cache.clear()
        assertEquals(0, cache.entryCount())
        assertEquals(0L, cache.totalBytesUsed())
    }
}

private fun createFakeSupertonic3PackDir(packDir: File) {
    File(packDir, "onnx").mkdirs()
    File(packDir, "voice_styles").mkdirs()
    File(packDir, "manifest.json").writeText(
        """
        {
          "pack_id": "${ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID}",
          "onnx_files": [
            "onnx/duration_predictor.onnx",
            "onnx/text_encoder.onnx",
            "onnx/vector_estimator.onnx",
            "onnx/vocoder.onnx"
          ],
          "sample_rate_hz": 44100
        }
        """.trimIndent(),
    )
    File(packDir, "onnx/tts.json").writeText(
        """
        {
          "ae": { "sample_rate": 44100, "base_chunk_size": 512 },
          "ttl": { "chunk_compress_factor": 6, "latent_dim": 24 }
        }
        """.trimIndent(),
    )
    val indexer = IntArray(256) { cp -> if (cp in 32..126) cp else -1 }
    File(packDir, "onnx/unicode_indexer.json").writeText(indexer.joinToString(prefix = "[", postfix = "]"))
    File(packDir, "voice_styles/F1.json").writeText(
        """
        {
          "style_ttl": { "dims": [1, 2, 4], "data": [[[0.1, 0.2, 0.3, 0.4], [0.5, 0.6, 0.7, 0.8]]] },
          "style_dp": { "dims": [1, 1, 4], "data": [[[0.1, 0.2, 0.3, 0.4]]] }
        }
        """.trimIndent(),
    )
    File(packDir, "onnx/duration_predictor.onnx").writeBytes(byteArrayOf(1, 2, 3))
    File(packDir, "onnx/text_encoder.onnx").writeBytes(byteArrayOf(4, 5, 6))
    File(packDir, "onnx/vector_estimator.onnx").writeBytes(byteArrayOf(7, 8, 9))
    File(packDir, "onnx/vocoder.onnx").writeBytes(byteArrayOf(10, 11, 12))
}

private data class ScriptedSessionConfig(
    val inputNames: Set<String>,
    val outputNames: Set<String>,
    val inputSpecs: Map<String, OnnxTensorSpec> = emptyMap(),
    val customMetadata: Map<String, String> = emptyMap(),
    val onRun: (
        floatInputs: Map<String, OnnxFloatTensor>,
        int64Inputs: Map<String, OnnxInt64Tensor>,
        int32Inputs: Map<String, OnnxInt32Tensor>,
    ) -> OnnxRunResult,
)

private class ScriptedOnnxSessionEngine(
    private val shouldThrowOnCreate: Boolean = false,
    private val factory: (File) -> ScriptedSessionConfig = {
        ScriptedSessionConfig(
            inputNames = setOf("input"),
            outputNames = setOf("output"),
            onRun = { _, _, _ -> OnnxRunResult(emptyMap()) },
        )
    },
) : OnnxSessionEngine {
    val createdCount = AtomicInteger(0)
    val closedCount = AtomicInteger(0)

    override fun createSession(modelFile: File): OnnxSessionHandle {
        createdCount.incrementAndGet()
        if (shouldThrowOnCreate) {
            throw RuntimeException("Simulated ORT load failure for ${modelFile.name}")
        }
        val cfg = factory(modelFile)
        return object : OnnxSessionHandle {
            override val modelPath: String = modelFile.absolutePath
            override val inputNames: Set<String> = cfg.inputNames
            override val outputNames: Set<String> = cfg.outputNames
            override val inputSpecs: Map<String, OnnxTensorSpec> = cfg.inputSpecs
            override val customMetadata: Map<String, String> = cfg.customMetadata

            override fun runInference(
                floatInputs: Map<String, OnnxFloatTensor>,
                int64Inputs: Map<String, OnnxInt64Tensor>,
                int32Inputs: Map<String, OnnxInt32Tensor>,
            ): OnnxRunResult = cfg.onRun(floatInputs, int64Inputs, int32Inputs)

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
    private val autoTriggerEndpoint: Boolean = false,
) : AsrAudioCapturePort {
    val startCount = AtomicInteger(0)
    val cancelCount = AtomicInteger(0)

    override fun startCapture(
        onRmsChanged: (Float) -> Unit,
        onEndpointDetected: () -> Unit,
    ): Boolean {
        startCount.incrementAndGet()
        onRmsChanged(0.42f)
        if (autoTriggerEndpoint) {
            onEndpointDetected()
        }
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
