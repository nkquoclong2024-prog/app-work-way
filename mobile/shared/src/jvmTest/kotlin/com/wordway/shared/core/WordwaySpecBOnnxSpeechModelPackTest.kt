package com.wordway.shared.core

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.shared.core.engine.EngineAskEvent
import com.wordway.shared.core.engine.EngineAskRequest
import com.wordway.shared.core.engine.LiteRtOnDeviceInferencePort
import com.wordway.shared.core.engine.NativeBenchmarkSample
import com.wordway.shared.core.engine.NativeLiteRtRuntimePort
import com.wordway.shared.core.engine.OnDeviceInferenceInput
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.InMemoryModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPrompt
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.PlatformOs
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
import com.wordway.shared.core.speech.CompositeNeuralSpeechRecognizerPort
import com.wordway.shared.core.speech.CompositeNeuralTextToSpeechPort
import com.wordway.shared.core.speech.NeuralAsrRunner
import com.wordway.shared.core.speech.NeuralTtsRunner
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.core.speech.OnnxSpeechPackRouter
import com.wordway.shared.core.speech.ResolvedSpeechPack
import com.wordway.shared.core.speech.SpeechMemoryGate
import com.wordway.shared.core.speech.SpeechRecognitionResult
import com.wordway.shared.core.speech.SpeechRecognizerPort
import com.wordway.shared.core.speech.TextToSpeechPort
import com.wordway.shared.db.WordwayDatabase
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpecBOnnxSpeechModelPackTest {
    private val baseUtcMs = 1_796_900_000_000L

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }

    private fun buildZipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun speechZipDescriptor(
        id: String,
        role: ModelPackRole,
        payload: ByteArray,
        extractedSizeBytes: Long = (payload.size * 2).toLong(),
        supportedLanguages: Set<LanguageCode> = LanguageCode.entries.toSet(),
        licenseSpdx: String = "Apache-2.0",
    ): ModelPackDescriptor =
        ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Test Speech Pack $id",
            version = "1.0.0",
            sizeBytes = payload.size.toLong(),
            checksumSha256 = sha256Hex(payload),
            fileName = "$id.zip",
            localFileName = id,
            downloadUrl = "",
            licenseSpdx = licenseSpdx,
            requiresCustomMirror = true,
            customMirrorNoticeVi = ModelPackCatalog.SPEECH_CUSTOM_MIRROR_NOTICE_VI,
            packRole = role,
            archiveFormat = ModelPackArchiveFormat.ZIP_ARCHIVE,
            extractedSizeBytes = extractedSizeBytes,
            supportedLanguages = supportedLanguages,
        )

    private fun staticTransferPort(payloadsByUrlSuffix: Map<String, ByteArray>): ModelPackTransferPort =
        object : ModelPackTransferPort {
            override fun isOnWifi(): Boolean = true

            override suspend fun executeSingleHop(
                request: SingleHopRequest,
                cancellation: TransferCancellationToken,
                onHeaders: (SingleHopHeaders) -> Boolean,
                onChunk: (buffer: ByteArray, length: Int) -> Unit,
            ): SingleHopOutcome {
                val payload =
                    payloadsByUrlSuffix.entries.firstOrNull { (suffix, _) -> request.url.endsWith(suffix) }?.value
                        ?: return SingleHopOutcome.TransportError("Missing fixture for ${request.url}")
                val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                if (onHeaders(headers)) {
                    onChunk(payload, payload.size)
                }
                return SingleHopOutcome.Completed(headers = headers, bytesStreamed = payload.size.toLong())
            }
        }

    @Test
    fun `speech pack catalog exposes all 4 ONNX packs in speechPackItems while preserving visibleV1Items`() {
        val speechDescriptors = ModelPackCatalog.speechPackDescriptors()
        assertEquals(
            listOf(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            ),
            speechDescriptors.map { it.id },
        )

        val supertonic = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, supertonic.tier)
        assertNull(supertonic.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_TTS, supertonic.packRole)
        assertEquals(ModelPackArchiveFormat.ZIP_ARCHIVE, supertonic.archiveFormat)
        assertEquals(LanguageCode.entries.toSet(), supertonic.supportedLanguages)
        assertEquals("OpenRAIL-M", supertonic.licenseSpdx)
        assertEquals("tts-supertonic3-multilang-v1.zip", supertonic.fileName)
        assertEquals("tts-supertonic3-multilang-v1", supertonic.localFileName)
        assertEquals(240_000_000L, supertonic.sizeBytes)
        assertEquals(280_000_000L, supertonic.extractedSizeBytes)
        assertEquals(520_000_000L, supertonic.requiredFreeBytesForInstall)
        assertTrue(supertonic.requiresCustomMirror)
        assertTrue(ModelPackCatalog.isSpeechPack(supertonic))

        val vieneu = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, vieneu.tier)
        assertNull(vieneu.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_TTS, vieneu.packRole)
        assertEquals(ModelPackArchiveFormat.ZIP_ARCHIVE, vieneu.archiveFormat)
        assertEquals(setOf(LanguageCode.VI, LanguageCode.EN), vieneu.supportedLanguages)
        assertEquals("Apache-2.0", vieneu.licenseSpdx)
        assertEquals("tts-vieneu-v3-nano-vi-v1.zip", vieneu.fileName)
        assertEquals("tts-vieneu-v3-nano-vi-v1", vieneu.localFileName)
        assertEquals(280_000_000L, vieneu.sizeBytes)
        assertEquals(320_000_000L, vieneu.extractedSizeBytes)
        assertEquals(600_000_000L, vieneu.requiredFreeBytesForInstall)
        assertTrue(vieneu.requiresCustomMirror)
        assertTrue(ModelPackCatalog.isSpeechPack(vieneu))

        val zipformer = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, zipformer.tier)
        assertNull(zipformer.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_ASR, zipformer.packRole)
        assertEquals(ModelPackArchiveFormat.ZIP_ARCHIVE, zipformer.archiveFormat)
        assertEquals(setOf(LanguageCode.VI), zipformer.supportedLanguages)
        assertEquals("Apache-2.0", zipformer.licenseSpdx)
        assertEquals("asr-zipformer-vi-30m-v1.zip", zipformer.fileName)
        assertEquals("asr-zipformer-vi-30m-v1", zipformer.localFileName)
        assertEquals(72_000_000L, zipformer.sizeBytes)
        assertEquals(85_000_000L, zipformer.extractedSizeBytes)
        assertEquals(157_000_000L, zipformer.requiredFreeBytesForInstall)
        assertTrue(zipformer.requiresCustomMirror)
        assertTrue(ModelPackCatalog.isSpeechPack(zipformer))

        val whisper =
            requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, whisper.tier)
        assertNull(whisper.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_ASR, whisper.packRole)
        assertEquals(ModelPackArchiveFormat.ZIP_ARCHIVE, whisper.archiveFormat)
        assertEquals(LanguageCode.entries.toSet(), whisper.supportedLanguages)
        assertEquals("MIT", whisper.licenseSpdx)
        assertEquals("asr-whisper-base-multilang-v1.zip", whisper.fileName)
        assertEquals("asr-whisper-base-multilang-v1", whisper.localFileName)
        assertEquals(105_000_000L, whisper.sizeBytes)
        assertEquals(125_000_000L, whisper.extractedSizeBytes)
        assertEquals(230_000_000L, whisper.requiredFreeBytesForInstall)
        assertTrue(whisper.requiresCustomMirror)
        assertTrue(ModelPackCatalog.isSpeechPack(whisper))

        val allowedLicenses = setOf("OpenRAIL-M", "Apache-2.0", "MIT")
        speechDescriptors.forEach { desc ->
            assertTrue(desc.licenseSpdx in allowedLicenses, "Unexpected license for ${desc.id}: ${desc.licenseSpdx}")
            assertFalse(desc.displayName.contains("espeak", ignoreCase = true))
            assertNotNull(desc.customMirrorNoticeVi)
            val title = WordwayDisplayLabels.offlinePackFriendlyTitleVi(desc.id)
            val subtitle = WordwayDisplayLabels.offlinePackFriendlySubtitleVi(desc.id)
            assertTrue(title.isNotBlank() && title != "Gói AI ngoại tuyến", "Missing title for ${desc.id}")
            assertTrue(
                subtitle.isNotBlank() && subtitle != "Hỗ trợ học ngoại tuyến riêng tư ngay trên thiết bị",
                "Missing subtitle for ${desc.id}",
            )
            assertFalse(title.contains("espeak", ignoreCase = true))
            assertFalse(subtitle.contains("espeak", ignoreCase = true))
        }

        createInMemorySqlDriver().use { driver ->
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                val uiState = core.modelPacks.state.value
                assertEquals(
                    listOf(
                        ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                        ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID,
                    ),
                    uiState.visibleV1Items.map { it.descriptor.id },
                )
                assertEquals(
                    speechDescriptors.map { it.id },
                    uiState.speechPackItems.map { it.descriptor.id },
                )
            }
        }
    }

    @Test
    fun `verified zip archive download extracts directory preserves across startup reconcile and reports path`() =
        runTest(StandardTestDispatcher()) {
            val supertonicZip =
                buildZipBytes(
                    mapOf(
                        "model.onnx" to ByteArray(2048) { 13 },
                        "vocab.json" to "{\"vi\": 1}".encodeToByteArray(),
                    ),
                )
            val zipformerZip =
                buildZipBytes(
                    mapOf(
                        "encoder-epoch-20-avg-10.int8.onnx" to ByteArray(1024) { 29 },
                        "tokens.txt" to "a 1\n".encodeToByteArray(),
                    ),
                )
            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = supertonicZip,
                    licenseSpdx = "OpenRAIL-M",
                )
            val zipformerDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = zipformerZip,
                    supportedLanguages = setOf(LanguageCode.VI),
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        supertonicDesc.fileName to supertonicZip,
                        zipformerDesc.fileName to zipformerZip,
                    ),
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc),
                    sessionScope = this,
                ).use { core ->
                    assertNull(core.modelPacks.installedDirectoryPath(supertonicDesc.id))
                    assertNull(core.modelPacks.installedFilePath(supertonicDesc.id))

                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()

                    val installedDir = assertNotNull(core.modelPacks.installedDirectoryPath(supertonicDesc.id))
                    assertTrue(installedDir.endsWith(supertonicDesc.localFileName))
                    assertNull(core.modelPacks.installedFilePath(supertonicDesc.id))
                    assertEquals(
                        supertonicDesc.checksumSha256,
                        storage.installedDirectories[supertonicDesc.localFileName]
                            ?.get(VERIFIED_ARCHIVE_MARKER_FILE)
                            ?.decodeToString(),
                    )
                    assertNull(storage.partFiles[supertonicDesc.localFileName])
                    assertIs<PackStage.Installed>(
                        core.modelPacks.state.value.speechPackItems
                            .first { it.descriptor.id == supertonicDesc.id }
                            .stage,
                    )

                    // Second download call detects already-installed directory
                    assertIs<PackDownloadOutcome.AlreadyInstalled>(core.modelPacks.downloadPack(supertonicDesc.id))

                    // Crash-window recovery: zipformer was DOWNLOADING in SQLite when atomic extraction finished
                    assertIs<ModelPackMutationOutcome.Succeeded>(
                        core.modelPacks.startDownload(zipformerDesc.id, 1024L * 1024L),
                    )
                    storage.installedDirectories[zipformerDesc.localFileName] =
                        mapOf(
                            "encoder-epoch-20-avg-10.int8.onnx" to ByteArray(1024) { 29 },
                            VERIFIED_ARCHIVE_MARKER_FILE to zipformerDesc.checksumSha256.encodeToByteArray(),
                        )
                    storage.partFiles[zipformerDesc.localFileName] = ByteArray(128) { 1 }
                }

                // Cold restart + startup reconciliation keeps supertonic and recovers zipformer via marker
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 60_000L),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc),
                    sessionScope = this,
                ).use { restarted ->
                    restarted.modelPacks.reconcileOnStartup()
                    assertNotNull(restarted.modelPacks.installedDirectoryPath(supertonicDesc.id))
                    assertNotNull(restarted.modelPacks.installedDirectoryPath(zipformerDesc.id))
                    assertNull(storage.partFiles[zipformerDesc.localFileName])
                    assertEquals(
                        ModelPackStatus.INSTALLED,
                        restarted.modelPacks.state.value.speechPackItems
                            .first { it.descriptor.id == zipformerDesc.id }
                            .status,
                    )

                    // External deletion of verified directory resets to NOT_DOWNLOADED on reconcile
                    storage.installedDirectories.remove(zipformerDesc.localFileName)
                    restarted.modelPacks.reconcileOnStartup()
                    assertNull(restarted.modelPacks.installedDirectoryPath(zipformerDesc.id))
                    assertEquals(
                        ModelPackStatus.NOT_DOWNLOADED,
                        restarted.modelPacks.state.value.speechPackItems
                            .first { it.descriptor.id == zipformerDesc.id }
                            .status,
                    )
                }
            }
        }

    @Test
    fun `corrupt and zip-slip archive failures roll back partial artifacts mark FAILED and keep other packs`() =
        runTest(StandardTestDispatcher()) {
            val validZip = buildZipBytes(mapOf("model.onnx" to ByteArray(1024) { 7 }))
            val zipSlipArchive = buildZipBytes(mapOf("../escape.onnx" to ByteArray(512) { 3 }))
            val corruptArchiveBytes = "not-a-valid-zip-payload".encodeToByteArray()

            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = validZip,
                    licenseSpdx = "OpenRAIL-M",
                )
            val zipformerDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = zipSlipArchive,
                    supportedLanguages = setOf(LanguageCode.VI),
                )
            val whisperDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = corruptArchiveBytes,
                    licenseSpdx = "MIT",
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        supertonicDesc.fileName to validZip,
                        zipformerDesc.fileName to zipSlipArchive,
                        whisperDesc.fileName to corruptArchiveBytes,
                    ),
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc, whisperDesc),
                    sessionScope = this,
                ).use { core ->
                    // 1. Install a valid pack first
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(supertonicDesc.id))

                    // 2. Zip-slip archive fails atomic commit, cleans bad .part, marks FAILED, preserves supertonic
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(zipformerDesc.id))
                    advanceUntilIdle()
                    assertNull(core.modelPacks.installedDirectoryPath(zipformerDesc.id))
                    assertNull(storage.partFiles[zipformerDesc.localFileName])
                    assertNull(storage.installedDirectories[zipformerDesc.localFileName])
                    val zipSlipStage =
                        assertIs<PackStage.Failed>(
                            core.modelPacks.state.value.speechPackItems
                                .first { it.descriptor.id == zipformerDesc.id }
                                .stage,
                        )
                    assertEquals(0L, zipSlipStage.downloadedBytes)
                    assertTrue(zipSlipStage.messageVi.contains("giải nén"))

                    // 3. Corrupt non-ZIP archive also rolls back cleanly
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(whisperDesc.id))
                    advanceUntilIdle()
                    assertNull(core.modelPacks.installedDirectoryPath(whisperDesc.id))
                    assertNull(storage.partFiles[whisperDesc.localFileName])
                    assertNull(storage.installedDirectories[whisperDesc.localFileName])
                    assertIs<PackStage.Failed>(
                        core.modelPacks.state.value.speechPackItems
                            .first { it.descriptor.id == whisperDesc.id }
                            .stage,
                    )

                    // Existing installed pack remains untouched!
                    assertNotNull(core.modelPacks.installedDirectoryPath(supertonicDesc.id))
                }
            }
        }

    @Test
    fun `archive pre-flight storage guard requires compressed plus extracted bytes`() =
        runTest(StandardTestDispatcher()) {
            val zipBytes = buildZipBytes(mapOf("model.onnx" to ByteArray(4096) { 5 }))
            val extractedBytes = 10_000L
            val desc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = zipBytes,
                    extractedSizeBytes = extractedBytes,
                )
            val totalRequired = desc.sizeBytes + extractedBytes
            assertEquals(totalRequired, desc.requiredFreeBytesForInstall)

            val storage = InMemoryModelPackStoragePort(freeBytes = totalRequired - 1L)
            val transfer = staticTransferPort(mapOf(desc.fileName to zipBytes))

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    // High-level downloadPack rejects with non-destructive InsufficientStorage prompt
                    val promptOutcome =
                        assertIs<PackDownloadOutcome.PromptRequired>(core.modelPacks.downloadPack(desc.id))
                    val storagePrompt = assertIs<PackPrompt.InsufficientStorage>(promptOutcome.prompt)
                    assertEquals(totalRequired, storagePrompt.requiredBytes)
                    assertEquals(totalRequired - 1L, storagePrompt.availableBytes)

                    // Low-level startDownload also enforces compressed + extracted requirement
                    val directFail =
                        assertIs<ModelPackMutationOutcome.Failed>(
                            core.modelPacks.startDownload(desc.id, freeStorageBytes = totalRequired - 1L),
                        )
                    val storageErr = assertIs<CoreError.InsufficientStorageForModelPack>(directFail.error)
                    assertEquals(totalRequired, storageErr.requiredBytes)

                    // Freeing exactly totalRequired bytes allows download & extraction to succeed
                    storage.freeBytes = totalRequired
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                }
            }
        }

    @Test
    fun `SpeechMemoryGate evicts ONNX before Gemma 4 blocks low-RAM reload and restores on finally`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                    // Assess as 6 GB RAM device (<= 6144 MB -> low-RAM constrained)
                    core.learner.assessDevice(
                        DeviceCapabilities(
                            os = PlatformOs.ANDROID,
                            totalRamMb = 6144,
                            availableMemoryMb = 2800,
                            freeStorageMb = 12_000L,
                            hasNpuOrNeuralEngine = false,
                            osMajorVersion = 34,
                        ),
                    )
                    val gate = core.speechMemoryGate
                    val timeline = mutableListOf<String>()
                    gate.registerEvictionListener { timeline.add("evict") }

                    assertFalse(gate.isCoreInferenceActive)
                    assertTrue(gate.canLoadOnnxSpeech())

                    val enteredGenerate = CompletableDeferred<Unit>()
                    val releaseGenerate = CompletableDeferred<Unit>()
                    var shouldThrowOnNextGenerate = false

                    val runtime =
                        object : NativeLiteRtRuntimePort {
                            override suspend fun prewarm(modelPath: String) {
                                timeline.add(
                                    "prewarm:active=${gate.isCoreInferenceActive}:canOnnx=${gate.canLoadOnnxSpeech()}",
                                )
                            }

                            override suspend fun generateStreaming(
                                modelPath: String,
                                prompt: String,
                                photoBytes: ByteArray?,
                                audioBytes: ByteArray?,
                                askId: String,
                                onChunk: (String) -> Unit,
                            ): String {
                                timeline.add(
                                    "generate-start:active=${gate.isCoreInferenceActive}:canOnnx=${gate.canLoadOnnxSpeech()}",
                                )
                                if (shouldThrowOnNextGenerate) {
                                    throw IllegalStateException("simulated native crash")
                                }
                                enteredGenerate.complete(Unit)
                                releaseGenerate.await()
                                val out = "OBJ: cup | cốc | /kʌp/\nVI: Đây là cốc.\nEN: cup.\n"
                                onChunk(out)
                                timeline.add("generate-end")
                                return out
                            }

                            override suspend fun runBenchmark(
                                modelPath: String,
                                prompt: String,
                                askId: String,
                            ): NativeBenchmarkSample {
                                timeline.add(
                                    "bench:active=${gate.isCoreInferenceActive}:canOnnx=${gate.canLoadOnnxSpeech()}",
                                )
                                return NativeBenchmarkSample(
                                    outputText = "A cup of coffee.",
                                    wallElapsedMs = 800L,
                                    ramUsedMb = 2_300,
                                )
                            }

                            override fun cancel(askId: String) = Unit

                            override fun close() = Unit
                        }

                    val inferencePort =
                        LiteRtOnDeviceInferencePort(
                            modelPathProvider = { "/models/core-offline-v1.litertlm" },
                            nativeRuntime = runtime,
                            ioDispatcher = dispatcher,
                            onBeforeNativeInference = { gate.onBeforeCoreInference() },
                            onAfterNativeInference = { gate.onAfterCoreInference() },
                        )

                    val input =
                        OnDeviceInferenceInput(
                            request =
                                EngineAskRequest(
                                    askId = "ask-ram-gate-1",
                                    idempotencyKey = "idem-ram-gate-1",
                                    trackId = "track-en",
                                    processingMode = ProcessingMode.OFFLINE,
                                    nativeLanguage = LanguageCode.VI,
                                    targetLanguage = TargetLanguage.EN,
                                    level = Level.A2,
                                    questionText = "Cái này là gì?",
                                ),
                            effectivePhotoUri = null,
                            followUpHistory = emptyList(),
                        )

                    // 1. Streaming inference evicts BEFORE native execution, blocks low-RAM ONNX mid-stream, restores after
                    val events = mutableListOf<EngineAskEvent>()
                    val job = launch { inferencePort.streamInference(input).collect { events.add(it) } }
                    advanceUntilIdle()
                    assertTrue(enteredGenerate.isCompleted)
                    assertTrue(gate.isCoreInferenceActive)
                    assertFalse(gate.canLoadOnnxSpeech())
                    assertEquals(
                        listOf("evict", "generate-start:active=true:canOnnx=false"),
                        timeline,
                    )

                    releaseGenerate.complete(Unit)
                    advanceUntilIdle()
                    job.join()

                    assertFalse(gate.isCoreInferenceActive)
                    assertTrue(gate.canLoadOnnxSpeech())
                    assertTrue(events.any { it is EngineAskEvent.ResponseCompleted })

                    // 2. Native exception still releases SpeechMemoryGate in finally
                    shouldThrowOnNextGenerate = true
                    val failedEvents =
                        inferencePort
                            .streamInference(
                                input.copy(
                                    request =
                                        input.request.copy(
                                            askId = "ask-ram-gate-err",
                                            idempotencyKey = "idem-err",
                                        ),
                                ),
                            ).toList()
                    assertTrue(failedEvents.any { it is EngineAskEvent.Failed })
                    assertFalse(gate.isCoreInferenceActive)
                    assertTrue(gate.canLoadOnnxSpeech())

                    // 3. Prewarm and benchmark also bracket SpeechMemoryGate
                    timeline.clear()
                    inferencePort.prewarmIfReady()
                    assertNotNull(
                        inferencePort.runBenchmark(
                            "/models/core-offline-v1.litertlm",
                            ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                        ),
                    )
                    assertEquals(
                        listOf(
                            "evict",
                            "prewarm:active=true:canOnnx=false",
                            "evict",
                            "bench:active=true:canOnnx=false",
                        ),
                        timeline,
                    )
                    assertFalse(gate.isCoreInferenceActive)
                    assertTrue(gate.canLoadOnnxSpeech())

                    // 4. High-RAM device (> 6 GB) allows concurrent ONNX speech even during core inference
                    val highRamGate = SpeechMemoryGate(isLowRamConstrained = { false })
                    var highRamEvictions = 0
                    highRamGate.registerEvictionListener { highRamEvictions++ }
                    highRamGate.onBeforeCoreInference()
                    assertEquals(1, highRamEvictions)
                    assertTrue(highRamGate.isCoreInferenceActive)
                    assertTrue(highRamGate.canLoadOnnxSpeech())
                    highRamGate.onAfterCoreInference()
                    assertFalse(highRamGate.isCoreInferenceActive)
                }
            }
        }

    @Test
    fun `CompositeNeuralTextToSpeechPort routes all 6 languages falls back on low-RAM Gemma 4 and runner error`() =
        runTest(StandardTestDispatcher()) {
            val supertonicZip = buildZipBytes(mapOf("supertonic.onnx" to ByteArray(512) { 1 }))
            val vieneuZip = buildZipBytes(mapOf("vieneu.onnx" to ByteArray(512) { 2 }))
            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = supertonicZip,
                    licenseSpdx = "OpenRAIL-M",
                )
            val vieneuDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = vieneuZip,
                    supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        supertonicDesc.fileName to supertonicZip,
                        vieneuDesc.fileName to vieneuZip,
                    ),
                )

            val neuralCalls = mutableListOf<Pair<ResolvedSpeechPack, LanguageCode>>()
            val fallbackCalls = mutableListOf<Pair<String, LanguageCode>>()
            var evictCount = 0
            var throwOnNeuralSpeak = false
            var preferredPackId: String? = null

            val neuralRunner =
                object : NeuralTtsRunner {
                    override suspend fun speak(
                        pack: ResolvedSpeechPack,
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        if (throwOnNeuralSpeak) {
                            throw IllegalStateException("ONNX runtime session error")
                        }
                        neuralCalls.add(pack to language)
                    }

                    override fun stop() = Unit

                    override fun evictSessions() {
                        evictCount++
                    }
                }
            val osFallbackTts =
                object : TextToSpeechPort {
                    override fun hasVoiceFor(language: LanguageCode): Boolean = language == LanguageCode.EN

                    override suspend fun speak(
                        text: String,
                        language: LanguageCode,
                        speechRate: Float,
                        voiceId: String?,
                    ) {
                        fallbackCalls.add(text to language)
                    }

                    override fun stop() = Unit
                }

            val gate = SpeechMemoryGate(isLowRamConstrained = { true })
            var coreRef: WordwayCore? = null
            val compositeTts =
                CompositeNeuralTextToSpeechPort(
                    neuralRunner = neuralRunner,
                    fallbackPort = osFallbackTts,
                    directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                    speechMemoryGate = gate,
                    preferredPackIdProvider = { preferredPackId },
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = compositeTts,
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc, vieneuDesc),
                    sessionScope = this,
                    speechMemoryGate = gate,
                ).use { core ->
                    coreRef = core
                    val tts = assertNotNull(core.ttsOrchestrator)

                    // 1. Before any ONNX pack is installed -> instant OS fallback
                    assertFalse(compositeTts.hasVoiceFor(LanguageCode.JA))
                    assertTrue(compositeTts.hasVoiceFor(LanguageCode.EN))
                    tts.speakText("Xin chào", LanguageCode.VI)
                    assertEquals(listOf("Xin chào" to LanguageCode.VI), fallbackCalls)
                    assertTrue(neuralCalls.isEmpty())

                    // 2. Install Supertonic 3 -> routes all 6 languages to Supertonic 3
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    LanguageCode.entries.forEach { lang ->
                        assertTrue(compositeTts.hasVoiceFor(lang))
                        tts.speakText("hello-$lang", lang)
                    }
                    assertEquals(6, neuralCalls.size)
                    assertTrue(neuralCalls.all { (pack, _) -> pack.packId == supertonicDesc.id })

                    // 3. Install VieNeu-TTS Nano -> VI & EN prefer VieNeu, JA/KO/ZH/FR stay Supertonic 3
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(vieneuDesc.id))
                    advanceUntilIdle()
                    neuralCalls.clear()
                    LanguageCode.entries.forEach { lang ->
                        tts.speakText("sample-$lang", lang)
                    }
                    val routedByLang = neuralCalls.associate { (pack, lang) -> lang to pack.packId }
                    assertEquals(vieneuDesc.id, routedByLang[LanguageCode.VI])
                    assertEquals(vieneuDesc.id, routedByLang[LanguageCode.EN])
                    assertEquals(supertonicDesc.id, routedByLang[LanguageCode.JA])
                    assertEquals(supertonicDesc.id, routedByLang[LanguageCode.KO])
                    assertEquals(supertonicDesc.id, routedByLang[LanguageCode.ZH])
                    assertEquals(supertonicDesc.id, routedByLang[LanguageCode.FR])

                    // 4. Explicit preference overrides VI/EN back to Supertonic 3
                    preferredPackId = supertonicDesc.id
                    neuralCalls.clear()
                    tts.speakText("Chào buổi sáng", LanguageCode.VI)
                    assertEquals(supertonicDesc.id, neuralCalls.single().first.packId)
                    preferredPackId = null

                    // 5. Mid-Gemma-4 inference on <= 6 GB RAM evicts ONNX and falls back to OS TTS
                    neuralCalls.clear()
                    fallbackCalls.clear()
                    val evictsBefore = evictCount
                    gate.onBeforeCoreInference()
                    assertEquals(evictsBefore + 1, evictCount)
                    tts.speakText("Đang stream Gemma 4", LanguageCode.VI)
                    assertTrue(neuralCalls.isEmpty())
                    assertEquals(listOf("Đang stream Gemma 4" to LanguageCode.VI), fallbackCalls)

                    // 6. After Gemma 4 finishes, ONNX TTS resumes automatically
                    gate.onAfterCoreInference()
                    fallbackCalls.clear()
                    tts.speakText("Hoàn tất Gemma 4", LanguageCode.VI)
                    assertEquals(vieneuDesc.id, neuralCalls.single().first.packId)
                    assertTrue(fallbackCalls.isEmpty())

                    // 7. Neural runner runtime error evicts session and falls back cleanly to OS TTS
                    throwOnNeuralSpeak = true
                    val evictsBeforeError = evictCount
                    tts.speakText("Fallback sau lỗi", LanguageCode.EN)
                    assertEquals(evictsBeforeError + 1, evictCount)
                    assertEquals(listOf("Fallback sau lỗi" to LanguageCode.EN), fallbackCalls)
                }
            }
        }

    @Test
    fun `CompositeNeuralSpeechRecognizerPort routes VI to Zipformer and 6 languages to Whisper with OS fallback`() =
        runTest(StandardTestDispatcher()) {
            val zipformerZip = buildZipBytes(mapOf("encoder.int8.onnx" to ByteArray(512) { 3 }))
            val whisperZip = buildZipBytes(mapOf("whisper-base.int8.onnx" to ByteArray(512) { 4 }))
            val zipformerDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = zipformerZip,
                    supportedLanguages = setOf(LanguageCode.VI),
                )
            val whisperDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = whisperZip,
                    licenseSpdx = "MIT",
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        zipformerDesc.fileName to zipformerZip,
                        whisperDesc.fileName to whisperZip,
                    ),
                )

            val neuralAsrCalls = mutableListOf<Pair<String, LanguageCode>>()
            val osFallbackCalls = mutableListOf<String>()
            var asrEvictCount = 0
            var neuralBehavior: (ResolvedSpeechPack, LanguageCode) -> SpeechRecognitionResult = { pack, lang ->
                SpeechRecognitionResult.Transcript("onnx:${pack.packId}:${lang.isoCode}")
            }

            val neuralAsrRunner =
                object : NeuralAsrRunner {
                    override suspend fun listenOnce(
                        pack: ResolvedSpeechPack,
                        language: LanguageCode,
                        languageTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                    ): SpeechRecognitionResult {
                        neuralAsrCalls.add(pack.packId to language)
                        return neuralBehavior(pack, language)
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit

                    override fun evictSessions() {
                        asrEvictCount++
                    }
                }
            val osFallbackAsr =
                object : SpeechRecognizerPort {
                    override fun isAvailable(language: LanguageCode): Boolean = true

                    override suspend fun listenOnce(
                        languageTag: String,
                        onPartial: (String) -> Unit,
                        onRmsChanged: (Float) -> Unit,
                    ): SpeechRecognitionResult {
                        osFallbackCalls.add(languageTag)
                        return SpeechRecognitionResult.Transcript("os:$languageTag")
                    }

                    override fun stopListening() = Unit

                    override fun cancel() = Unit
                }

            val gate = SpeechMemoryGate(isLowRamConstrained = { true })
            var coreRef: WordwayCore? = null
            val compositeAsr =
                CompositeNeuralSpeechRecognizerPort(
                    neuralRunner = neuralAsrRunner,
                    fallbackPort = osFallbackAsr,
                    directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                    speechMemoryGate = gate,
                )

            assertEquals(LanguageCode.VI, OnnxSpeechPackRouter.parseLanguageTag("vi-VN"))
            assertEquals(LanguageCode.JA, OnnxSpeechPackRouter.parseLanguageTag("ja-JP"))
            assertNull(OnnxSpeechPackRouter.parseLanguageTag("de-DE"))

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(zipformerDesc, whisperDesc),
                    sessionScope = this,
                    speechRecognizerPort = compositeAsr,
                    speechMemoryGate = gate,
                ).use { core ->
                    coreRef = core

                    // 1. No ONNX ASR installed -> OS fallback
                    val noPackRes =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("vi-VN"))
                    assertEquals("os:vi-VN", noPackRes.text)
                    assertTrue(neuralAsrCalls.isEmpty())

                    // 2. Install Whisper Base -> covers all 6 languages (including VI when Zipformer absent)
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(whisperDesc.id))
                    advanceUntilIdle()
                    val tags = listOf("vi-VN", "en-US", "ja-JP", "ko-KR", "zh-CN", "fr-FR")
                    tags.forEach { tag ->
                        val res = assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce(tag))
                        assertTrue(res.text.startsWith("onnx:${whisperDesc.id}:"))
                    }
                    assertEquals(6, neuralAsrCalls.size)

                    // 3. Install Zipformer-vi -> VI switches to Zipformer while EN/JA/KO/ZH/FR stay Whisper
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(zipformerDesc.id))
                    advanceUntilIdle()
                    neuralAsrCalls.clear()
                    val viRes = assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("vi-VN"))
                    assertEquals("onnx:${zipformerDesc.id}:vi", viRes.text)
                    val jaRes = assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("ja-JP"))
                    assertEquals("onnx:${whisperDesc.id}:ja", jaRes.text)

                    // 4. Low-RAM active Gemma 4 evicts ASR and falls back to OS ASR
                    osFallbackCalls.clear()
                    val evictsBefore = asrEvictCount
                    gate.onBeforeCoreInference()
                    assertEquals(evictsBefore + 1, asrEvictCount)
                    val gatedRes =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("vi-VN"))
                    assertEquals("os:vi-VN", gatedRes.text)
                    gate.onAfterCoreInference()

                    // 5. Neural runner exception & Unavailable fall back to OS ASR
                    neuralBehavior = { _, _ -> throw RuntimeException("decoder init failed") }
                    val errFallback =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("en-US"))
                    assertEquals("os:en-US", errFallback.text)

                    neuralBehavior = { _, _ -> SpeechRecognitionResult.Unavailable("missing runtime") }
                    val unavailFallback =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("fr-FR"))
                    assertEquals("os:fr-FR", unavailFallback.text)

                    // 6. Cancelled & Failed return directly (do NOT open a second OS mic session)
                    osFallbackCalls.clear()
                    neuralBehavior = { _, _ -> SpeechRecognitionResult.Cancelled }
                    assertEquals(SpeechRecognitionResult.Cancelled, core.speechRecognizer.listenOnce("vi-VN"))
                    neuralBehavior = { _, _ -> SpeechRecognitionResult.Failed("Không nghe thấy giọng nói") }
                    assertIs<SpeechRecognitionResult.Failed>(core.speechRecognizer.listenOnce("vi-VN"))
                    assertTrue(osFallbackCalls.isEmpty())
                }
            }
        }

    @Test
    fun `canonical snake_case OnnxSpeechPackManifest parses shared fixture and rejects traversal or camelCase`() {
        var current = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize()
        while (!current.resolve("contracts/fixtures/onnx-speech-manifest.json").exists()) {
            current = current.parent
                ?: error("Could not locate contracts/fixtures/onnx-speech-manifest.json")
        }
        val fixtureJson = current.resolve("contracts/fixtures/onnx-speech-manifest.json").readText()
        val parsed =
            assertNotNull(
                OnnxSpeechPackManifest.parseJson(
                    raw = fixtureJson,
                    expectedPackId = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ),
            )
        assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, parsed.packId)
        assertEquals(listOf("weights/acoustic.onnx", "weights/vocoder.onnx"), parsed.onnxFiles)
        assertEquals(24_000, parsed.sampleRateHz)
        assertEquals("tokens.txt", parsed.tokensFile)
        assertEquals("weights/acoustic.onnx", parsed.entryModel)
        assertEquals(listOf("weights/acoustic.onnx", "weights/vocoder.onnx"), parsed.orderedOnnxFiles)

        // Rejects camelCase legacy keys, traversal, non-.onnx entries, blank pack_id, and invalid sample rate
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"packId":"tts-supertonic3-multilang-v1","models":["a.onnx"],"sampleRateHz":24000}""",
            ),
        )
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"pack_id":"tts-supertonic3-multilang-v1","onnx_files":["../escape.onnx"],"sample_rate_hz":24000}""",
            ),
        )
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"pack_id":"tts-supertonic3-multilang-v1","onnx_files":["./.wordway-verified-sha256"],"sample_rate_hz":24000}""",
            ),
        )
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"pack_id":"   ","onnx_files":["a.onnx"],"sample_rate_hz":24000}""",
            ),
        )
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"pack_id":"tts-supertonic3-multilang-v1","onnx_files":["a.bin"],"sample_rate_hz":24000}""",
            ),
        )
        assertNull(
            OnnxSpeechPackManifest.parseJson(
                """{"pack_id":"tts-supertonic3-multilang-v1","onnx_files":["a.onnx"],"sample_rate_hz":1000}""",
            ),
        )
    }

    @Test
    fun `SQLite v4 to v5 migration adds preferred_tts_pack_id and persists TTS selector choice`() {
        assertEquals(5L, WordwayDatabase.Schema.version)
        val properties = Properties().apply { put("foreign_keys", "true") }
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, properties).use { driver ->
            WordwayDatabase.Schema.create(driver)
            driver.execute(null, "PRAGMA foreign_keys = OFF;", 0)
            driver.execute(null, "DROP TABLE learner_profile;", 0)
            driver.execute(
                null,
                """
                CREATE TABLE learner_profile (
                    id TEXT NOT NULL PRIMARY KEY,
                    native_language TEXT NOT NULL DEFAULT 'vi' CHECK (native_language = 'vi'),
                    active_track_id TEXT REFERENCES tracks(id) ON DELETE SET NULL,
                    processing_mode TEXT NOT NULL DEFAULT 'OFFLINE' CHECK (processing_mode IN ('OFFLINE', 'CLOUD')),
                    device_tier TEXT CHECK (device_tier IS NULL OR device_tier IN ('A', 'B', 'C')),
                    offline_benchmark_passed INTEGER CHECK (offline_benchmark_passed IS NULL OR offline_benchmark_passed IN (0, 1)),
                    auto_save_enabled INTEGER NOT NULL DEFAULT 0 CHECK (auto_save_enabled IN (0, 1)),
                    battery_saver_enabled INTEGER NOT NULL DEFAULT 0 CHECK (battery_saver_enabled IN (0, 1)),
                    hands_free_enabled INTEGER NOT NULL DEFAULT 0 CHECK (hands_free_enabled IN (0, 1)),
                    persona TEXT NOT NULL DEFAULT 'BUDDY' CHECK (persona IN ('BUDDY', 'COACH', 'TRAVELER')),
                    active_core_pack_id TEXT NOT NULL DEFAULT 'core-offline-v1',
                    last_benchmark_json TEXT,
                    created_at_utc_ms INTEGER NOT NULL,
                    updated_at_utc_ms INTEGER NOT NULL,
                    onboarding_completed INTEGER NOT NULL DEFAULT 0 CHECK (onboarding_completed IN (0, 1)),
                    daily_goal_minutes INTEGER NOT NULL DEFAULT 10 CHECK (daily_goal_minutes IN (5, 10, 15, 20)),
                    sound_effects_enabled INTEGER NOT NULL DEFAULT 1 CHECK (sound_effects_enabled IN (0, 1)),
                    background_music_enabled INTEGER NOT NULL DEFAULT 1 CHECK (background_music_enabled IN (0, 1)),
                    haptics_enabled INTEGER NOT NULL DEFAULT 1 CHECK (haptics_enabled IN (0, 1)),
                    tts_speech_rate REAL NOT NULL DEFAULT 1.0 CHECK (tts_speech_rate >= 0.5 AND tts_speech_rate <= 1.5),
                    tts_auto_play INTEGER NOT NULL DEFAULT 1 CHECK (tts_auto_play IN (0, 1))
                );
                """.trimIndent(),
                0,
            )
            driver.execute(
                null,
                "INSERT INTO learner_profile VALUES ('learner-v4','vi',NULL,'OFFLINE','B',1,0,0,0,'BUDDY','core-offline-v1',NULL,1000,1000,1,10,1,1,1,1.0,1);",
                0,
            )
            driver.execute(null, "PRAGMA foreign_keys = ON;", 0)

            WordwayDatabase.Schema.migrate(driver, oldVersion = 4L, newVersion = 5L)

            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs)).use { core ->
                assertNull(core.learner.current().preferredTtsPackId)
                val updated =
                    core.learner.setPreferredTtsPackId(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID)
                assertEquals(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID, updated.preferredTtsPackId)

                assertFailsWith<IllegalArgumentException> {
                    core.learner.setPreferredTtsPackId(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID)
                }
            }

            // Restart confirms persistence in SQLite
            WordwayCore(driver = driver, clock = FakeClock(utcMs = baseUtcMs + 10_000L)).use { restarted ->
                assertEquals(
                    ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    restarted.learner.current().preferredTtsPackId,
                )
                assertEquals(
                    ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID,
                    restarted.learner
                        .setPreferredTtsPackId(ModelPackCatalog.SPEECH_TTS_VIENEU_NANO_PACK_ID)
                        .preferredTtsPackId,
                )
                assertNull(restarted.learner.setPreferredTtsPackId(null).preferredTtsPackId)
            }
        }
    }

    @Test
    fun `reconcileOnStartup deletes orphaned or corrupted-marker ZIP archive directories and keeps canonical copy`() =
        runTest(StandardTestDispatcher()) {
            val supertonicZip = buildZipBytes(mapOf("model.onnx" to ByteArray(512) { 9 }))
            val zipformerZip = buildZipBytes(mapOf("encoder.onnx" to ByteArray(512) { 4 }))
            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = supertonicZip,
                    licenseSpdx = "OpenRAIL-M",
                )
            val zipformerDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    payload = zipformerZip,
                    supportedLanguages = setOf(LanguageCode.VI),
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        supertonicDesc.fileName to supertonicZip,
                        zipformerDesc.fileName to zipformerZip,
                    ),
                )

            // Verify canonical GLOSSARY Vietnamese terms for Whisper Base subtitle
            val whisperSubtitle =
                WordwayDisplayLabels.offlinePackFriendlySubtitleVi(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)
            assertTrue(whisperSubtitle.contains("Lượt hỏi"))
            assertTrue(whisperSubtitle.contains("Kiểm tra nhận từ"))
            assertFalse(whisperSubtitle.contains("WordCheck"))

            // Verify SpeechMemoryGate atomic acquire/release + isLowRamConstrained helper
            assertTrue(SpeechMemoryGate.isLowRamConstrained(null))
            assertTrue(SpeechMemoryGate.isLowRamConstrained(6144))
            assertFalse(SpeechMemoryGate.isLowRamConstrained(8192))
            val gate = SpeechMemoryGate(isLowRamConstrained = { true })
            assertTrue(gate.tryAcquireSpeechExecution())
            assertTrue(gate.isSpeechExecutionActive)
            gate.releaseSpeechExecution()
            assertFalse(gate.isSpeechExecutionActive)
            gate.onBeforeCoreInference()
            assertFalse(gate.tryAcquireSpeechExecution())
            gate.onAfterCoreInference()
            assertTrue(gate.tryAcquireSpeechExecution())
            gate.releaseSpeechExecution()

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc, zipformerDesc),
                    sessionScope = this,
                ).use { core ->
                    // 1. Install supertonic cleanly, then corrupt its marker digest on disk
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(supertonicDesc.id))
                    storage.installedDirectories[supertonicDesc.localFileName] =
                        mapOf(
                            "model.onnx" to ByteArray(512) { 9 },
                            VERIFIED_ARCHIVE_MARKER_FILE to "0".repeat(64).encodeToByteArray(),
                        )

                    // 2. Seed an orphaned zipformer directory WITHOUT a marker alongside a valid .part file
                    storage.installedDirectories[zipformerDesc.localFileName] =
                        mapOf("encoder.onnx" to ByteArray(512) { 4 })
                    storage.partFiles[zipformerDesc.localFileName] = ByteArray(128) { 2 }

                    // Startup reconcile deletes BOTH corrupted/markerless directories while preserving .part
                    core.modelPacks.reconcileOnStartup()
                    assertNull(storage.installedDirectories[supertonicDesc.localFileName])
                    assertNull(storage.installedDirectories[zipformerDesc.localFileName])
                    assertNotNull(storage.partFiles[zipformerDesc.localFileName])
                    assertEquals(
                        ModelPackStatus.NOT_DOWNLOADED,
                        core.modelPacks.state.value.speechPackItems
                            .first { it.descriptor.id == supertonicDesc.id }
                            .status,
                    )
                }
            }
        }
}
