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
import com.wordway.shared.core.packs.ModelPackRemoteFile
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
    fun `speech pack catalog exposes 3 runnable ONNX packs in speechPackItems while preserving visibleV1Items`() {
        val speechDescriptors = ModelPackCatalog.speechPackDescriptors()
        assertEquals(
            listOf(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            ),
            speechDescriptors.map { it.id },
        )
        assertEquals(3, speechDescriptors.size)

        assertEquals(
            listOf(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
            ),
            ModelPackCatalog.onboardingSpeechPackIds(TargetLanguage.EN),
        )
        listOf(TargetLanguage.JA, TargetLanguage.KO, TargetLanguage.FR).forEach { targetLang ->
            assertEquals(
                listOf(
                    ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                ),
                ModelPackCatalog.onboardingSpeechPackIds(targetLang),
            )
        }
        assertEquals(
            listOf(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID),
            ModelPackCatalog.onboardingSpeechPackIds(TargetLanguage.ZH),
        )

        val sha256HexRegex = Regex("^[0-9a-f]{64}$")

        val supertonic = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, supertonic.tier)
        assertNull(supertonic.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_TTS, supertonic.packRole)
        assertEquals(ModelPackArchiveFormat.MULTI_FILE_MANIFEST, supertonic.archiveFormat)
        assertEquals(
            setOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.JA, LanguageCode.KO, LanguageCode.FR),
            supertonic.supportedLanguages,
        )
        assertEquals("OpenRAIL-M", supertonic.licenseSpdx)
        assertEquals("tts-supertonic3-multilang-v1", supertonic.localFileName)
        assertEquals(398_944_996L, supertonic.sizeBytes)
        assertEquals(398_944_996L, supertonic.extractedSizeBytes)
        assertEquals(
            398_944_996L + ModelPackDescriptor.MULTI_FILE_HEADROOM_BYTES,
            supertonic.requiredFreeBytesForInstall,
        )
        assertEquals(
            "005fca38c92c25b22678a3ad2ddd8228596c0c0d39490d1df97317f3bb9812f4",
            supertonic.checksumSha256,
        )
        assertEquals(8, supertonic.remoteFiles.size)
        assertFalse(supertonic.requiresCustomMirror)
        assertNull(supertonic.customMirrorNoticeVi)
        assertTrue(ModelPackCatalog.isSpeechPack(supertonic))

        val zipformer = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, zipformer.tier)
        assertNull(zipformer.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_ASR, zipformer.packRole)
        assertEquals(ModelPackArchiveFormat.MULTI_FILE_MANIFEST, zipformer.archiveFormat)
        assertEquals(setOf(LanguageCode.VI), zipformer.supportedLanguages)
        assertEquals("Apache-2.0", zipformer.licenseSpdx)
        assertEquals("asr-zipformer-vi-30m-v1", zipformer.localFileName)
        assertEquals(77_371_172L, zipformer.sizeBytes)
        assertEquals(77_371_172L, zipformer.extractedSizeBytes)
        assertEquals(
            77_371_172L + ModelPackDescriptor.MULTI_FILE_HEADROOM_BYTES,
            zipformer.requiredFreeBytesForInstall,
        )
        assertEquals(
            "ec1df0ccc9265b95bdbe32026cd15c684cf40ec8eeb201e0ba7867b320615ab0",
            zipformer.checksumSha256,
        )
        assertEquals(5, zipformer.remoteFiles.size)
        assertFalse(zipformer.requiresCustomMirror)
        assertNull(zipformer.customMirrorNoticeVi)
        assertTrue(ModelPackCatalog.isSpeechPack(zipformer))

        val whisper =
            requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID))
        assertEquals(ModelPackTier.TARGET_LANGUAGE, whisper.tier)
        assertNull(whisper.targetLanguage)
        assertEquals(ModelPackRole.SPEECH_ASR, whisper.packRole)
        assertEquals(ModelPackArchiveFormat.MULTI_FILE_MANIFEST, whisper.archiveFormat)
        assertEquals(LanguageCode.entries.toSet(), whisper.supportedLanguages)
        assertEquals("MIT", whisper.licenseSpdx)
        assertEquals("asr-whisper-base-multilang-v1", whisper.localFileName)
        assertEquals(160_609_290L, whisper.sizeBytes)
        assertEquals(160_609_290L, whisper.extractedSizeBytes)
        assertEquals(
            160_609_290L + ModelPackDescriptor.MULTI_FILE_HEADROOM_BYTES,
            whisper.requiredFreeBytesForInstall,
        )
        assertEquals(
            "c60da1c9c86b520adaafdf1788c05998c97d10e7c1355fcb41dbba5f2422c1dc",
            whisper.checksumSha256,
        )
        assertEquals(3, whisper.remoteFiles.size)
        assertFalse(whisper.requiresCustomMirror)
        assertNull(whisper.customMirrorNoticeVi)
        assertTrue(ModelPackCatalog.isSpeechPack(whisper))

        val allowedLicenses = setOf("OpenRAIL-M", "Apache-2.0", "MIT")
        speechDescriptors.forEach { desc ->
            assertTrue(desc.licenseSpdx in allowedLicenses, "Unexpected license for ${desc.id}: ${desc.licenseSpdx}")
            assertFalse(desc.displayName.contains("espeak", ignoreCase = true))
            assertFalse(desc.requiresCustomMirror)
            assertNull(desc.customMirrorNoticeVi)
            assertTrue(desc.downloadUrl.startsWith("https://huggingface.co/"), "Expected HF URL for ${desc.id}")
            assertTrue(desc.remoteFiles.isNotEmpty(), "Expected remoteFiles for ${desc.id}")
            assertEquals(
                desc.sizeBytes,
                desc.remoteFiles.sumOf { it.sizeBytes },
                "Sum of remoteFiles sizes must equal total sizeBytes for ${desc.id}",
            )
            val remotePaths = desc.remoteFiles.map { it.relativePath }.toSet()
            desc.remoteFiles.forEach { rf ->
                assertTrue(
                    rf.downloadUrl.startsWith("https://huggingface.co/"),
                    "Expected HF URL for ${rf.relativePath}",
                )
                assertTrue(
                    sha256HexRegex.matches(rf.checksumSha256),
                    "Expected 64-char SHA-256 for ${rf.relativePath}",
                )
                assertEquals(
                    rf.relativePath,
                    OnnxSpeechPackManifest.normalizeRelativePath(rf.relativePath, requireOnnxExtension = false),
                )
            }
            val manifest = assertNotNull(desc.speechManifest, "Missing speechManifest for ${desc.id}")
            assertEquals(desc.id, manifest.packId)
            manifest.onnxFiles.forEach { onnx -> assertTrue(onnx in remotePaths, "$onnx missing from ${desc.id}") }
            manifest.tokensFile?.let { tok -> assertTrue(tok in remotePaths, "$tok missing from ${desc.id}") }
            manifest.entryModel?.let { entry -> assertTrue(entry in remotePaths, "$entry missing from ${desc.id}") }
            assertEquals(
                manifest,
                OnnxSpeechPackManifest.parseJson(manifest.toJson(), expectedPackId = desc.id),
                "speechManifest toJson -> parseJson round-trip failed for ${desc.id}",
            )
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
                // Direct HuggingFace packs are immediately downloadable (NotDownloaded, never MirrorUnavailable)
                uiState.speechPackItems.forEach { item ->
                    assertIs<PackStage.NotDownloaded>(item.stage)
                }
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
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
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

                    // 4. High-RAM device (> 6 GB) retains warm ONNX speech sessions across core inference (ADR-0014)
                    val highRamGate = SpeechMemoryGate(isLowRamConstrained = { false })
                    var highRamEvictions = 0
                    highRamGate.registerEvictionListener { highRamEvictions++ }
                    highRamGate.onBeforeCoreInference()
                    assertEquals(0, highRamEvictions)
                    assertTrue(highRamGate.isCoreInferenceActive)
                    assertTrue(highRamGate.canLoadOnnxSpeech())
                    highRamGate.onAfterCoreInference()
                    assertFalse(highRamGate.isCoreInferenceActive)
                    // Explicit OS memory-pressure eviction (onTrimMemory) still evicts unconditionally
                    highRamGate.evictAll()
                    assertEquals(1, highRamEvictions)
                }
            }
        }

    @Test
    fun `CompositeNeuralTextToSpeechPort routes 5 Supertonic languages, sends ZH to OS TTS, and falls back on error`() =
        runTest(StandardTestDispatcher()) {
            val supertonicZip = buildZipBytes(mapOf("supertonic.onnx" to ByteArray(512) { 1 }))
            val supertonicSupported =
                setOf(LanguageCode.VI, LanguageCode.EN, LanguageCode.JA, LanguageCode.KO, LanguageCode.FR)
            val supertonicDesc =
                speechZipDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    payload = supertonicZip,
                    supportedLanguages = supertonicSupported,
                    licenseSpdx = "OpenRAIL-M",
                )
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                staticTransferPort(
                    mapOf(
                        supertonicDesc.fileName to supertonicZip,
                    ),
                )

            val neuralCalls = mutableListOf<Pair<ResolvedSpeechPack, LanguageCode>>()
            val fallbackCalls = mutableListOf<Pair<String, LanguageCode>>()
            val diagnostics = mutableListOf<String>()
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
                    onFallbackDiagnostic = { diagnostics.add(it) },
                )

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    textToSpeechPort = compositeTts,
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/speech",
                    modelPackCatalogDescriptors = listOf(supertonicDesc),
                    sessionScope = this,
                    speechMemoryGate = gate,
                ).use { core ->
                    coreRef = core
                    val tts = assertNotNull(core.ttsOrchestrator)

                    // 1. Before any ONNX pack is installed -> instant OS fallback, system engine recorded
                    assertFalse(compositeTts.hasVoiceFor(LanguageCode.JA))
                    assertTrue(compositeTts.hasVoiceFor(LanguageCode.EN))
                    tts.speakText("Xin chào", LanguageCode.VI)
                    assertEquals(listOf("Xin chào" to LanguageCode.VI), fallbackCalls)
                    assertTrue(neuralCalls.isEmpty())
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    assertNull(core.lastOnnxTtsFallbackReason.value)

                    // 2. Install Supertonic 3 -> auto-activates preferredTtsPackId, routes VI/EN/JA/KO/FR, leaves ZH on OS TTS
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(supertonicDesc.id))
                    advanceUntilIdle()
                    assertEquals(supertonicDesc.id, core.learner.current().preferredTtsPackId)
                    fallbackCalls.clear()
                    supertonicSupported.forEach { lang ->
                        assertTrue(compositeTts.hasVoiceFor(lang))
                        tts.speakText("hello-$lang", lang)
                    }
                    assertEquals(5, neuralCalls.size)
                    assertTrue(neuralCalls.all { (pack, _) -> pack.packId == supertonicDesc.id })
                    assertEquals(supertonicDesc.id, core.lastTtsEngineUsed.value)
                    assertNull(core.lastOnnxTtsFallbackReason.value)

                    // Chinese (ZH) is omitted by Supertonic 3 -> resolves null and routes cleanly to OS TTS without error
                    assertFalse(compositeTts.hasVoiceFor(LanguageCode.ZH))
                    assertNull(
                        OnnxSpeechPackRouter.resolveTtsPack(
                            language = LanguageCode.ZH,
                            preferredPackId = supertonicDesc.id,
                            directoryLookup = { core.modelPacks.installedDirectoryPath(it) },
                        ),
                    )
                    tts.speakText("你好", LanguageCode.ZH)
                    assertEquals(listOf("你好" to LanguageCode.ZH), fallbackCalls)
                    assertEquals(5, neuralCalls.size)
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    assertNull(core.lastOnnxTtsFallbackReason.value)

                    // 3. Stale/removed persisted preferred pack ID falls back seamlessly to Supertonic 3
                    preferredPackId = "tts-legacy-removed-pack-v1"
                    neuralCalls.clear()
                    tts.speakText("Chào buổi sáng", LanguageCode.VI)
                    assertEquals(supertonicDesc.id, neuralCalls.single().first.packId)
                    assertEquals(supertonicDesc.id, core.lastTtsEngineUsed.value)
                    preferredPackId = null

                    // 4. Mid-Gemma-4 inference on <= 6 GB RAM evicts ONNX, records diagnostic, falls back to OS TTS
                    neuralCalls.clear()
                    fallbackCalls.clear()
                    val evictsBefore = evictCount
                    gate.onBeforeCoreInference()
                    assertEquals(evictsBefore + 1, evictCount)
                    tts.speakText("Đang stream Gemma 4", LanguageCode.VI)
                    assertTrue(neuralCalls.isEmpty())
                    assertEquals(listOf("Đang stream Gemma 4" to LanguageCode.VI), fallbackCalls)
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    assertEquals(
                        CompositeNeuralTextToSpeechPort.LOW_RAM_TTS_FALLBACK_REASON_VI,
                        core.lastOnnxTtsFallbackReason.value,
                    )

                    // 5. After Gemma 4 finishes, ONNX TTS resumes automatically and clears fallback diagnostic
                    gate.onAfterCoreInference()
                    fallbackCalls.clear()
                    tts.speakText("Hoàn tất Gemma 4", LanguageCode.VI)
                    assertEquals(supertonicDesc.id, neuralCalls.single().first.packId)
                    assertTrue(fallbackCalls.isEmpty())
                    assertEquals(supertonicDesc.id, core.lastTtsEngineUsed.value)
                    assertNull(core.lastOnnxTtsFallbackReason.value)

                    // 6. Neural runner runtime error evicts session, records explicit diagnostic, falls back to OS TTS
                    throwOnNeuralSpeak = true
                    val evictsBeforeError = evictCount
                    tts.speakText("Fallback sau lỗi", LanguageCode.EN)
                    assertEquals(evictsBeforeError + 1, evictCount)
                    assertEquals(listOf("Fallback sau lỗi" to LanguageCode.EN), fallbackCalls)
                    assertEquals(CompositeNeuralTextToSpeechPort.ENGINE_SYSTEM_TTS, core.lastTtsEngineUsed.value)
                    val errReason = assertNotNull(core.lastOnnxTtsFallbackReason.value)
                    assertTrue(errReason.contains(supertonicDesc.id))
                    assertTrue(errReason.contains("IllegalStateException"))
                    assertTrue(errReason.contains("ONNX runtime session error"))
                    assertTrue(diagnostics.any { it.contains("ONNX runtime session error") })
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
            val asrDiagnostics = mutableListOf<String>()
            val compositeAsr =
                CompositeNeuralSpeechRecognizerPort(
                    neuralRunner = neuralAsrRunner,
                    fallbackPort = osFallbackAsr,
                    directoryLookup = { packId -> coreRef?.modelPacks?.installedDirectoryPath(packId) },
                    speechMemoryGate = gate,
                    onFallbackDiagnostic = { asrDiagnostics.add(it) },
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

                    // 5. Neural runner exception & Unavailable emit diagnostics and fall back to OS ASR
                    neuralBehavior = { _, _ -> throw RuntimeException("decoder init failed") }
                    val errFallback =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("en-US"))
                    assertEquals("os:en-US", errFallback.text)
                    assertEquals(CompositeNeuralSpeechRecognizerPort.ENGINE_SYSTEM_ASR, core.lastAsrEngineUsed.value)
                    assertTrue(
                        core.lastOnnxAsrFallbackReason.value
                            .orEmpty()
                            .contains("decoder init failed"),
                    )

                    neuralBehavior = { _, _ -> SpeechRecognitionResult.Unavailable("missing runtime") }
                    val unavailFallback =
                        assertIs<SpeechRecognitionResult.Transcript>(core.speechRecognizer.listenOnce("fr-FR"))
                    assertEquals("os:fr-FR", unavailFallback.text)
                    assertTrue(
                        core.lastOnnxAsrFallbackReason.value
                            .orEmpty()
                            .contains("missing runtime"),
                    )
                    assertTrue(asrDiagnostics.any { it.contains("decoder init failed") })
                    assertTrue(asrDiagnostics.any { it.contains("missing runtime") })

                    // 6. Cancelled & Failed return directly (do NOT open a second OS mic session)
                    osFallbackCalls.clear()
                    neuralBehavior = { _, _ -> SpeechRecognitionResult.Cancelled }
                    assertEquals(SpeechRecognitionResult.Cancelled, core.speechRecognizer.listenOnce("vi-VN"))
                    assertNull(core.lastOnnxAsrFallbackReason.value)
                    assertEquals(zipformerDesc.id, core.lastAsrEngineUsed.value)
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
    fun `SQLite v4 to v6 migration adds preferred_tts_pack_id and persists TTS selector choice`() {
        assertEquals(8L, WordwayDatabase.Schema.version)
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

            WordwayDatabase.Schema.migrate(driver, oldVersion = 4L, newVersion = 6L)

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
                assertFailsWith<IllegalArgumentException> {
                    restarted.learner.setPreferredTtsPackId("tts-removed-pack-v1")
                }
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

            // Verify canonical GLOSSARY Vietnamese terms for multilingual ASR subtitle
            val whisperSubtitle =
                WordwayDisplayLabels.offlinePackFriendlySubtitleVi(ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID)
            assertTrue(whisperSubtitle.contains("Luyện nói"))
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

    private fun multiFileSpeechDescriptor(
        id: String,
        role: ModelPackRole,
        filesByPath: Map<String, ByteArray>,
        baseUrl: String = "https://huggingface.co/wordway-test/$id/resolve/main",
        manifest: OnnxSpeechPackManifest? =
            OnnxSpeechPackManifest(
                packId = id,
                onnxFiles = filesByPath.keys.filter { it.endsWith(".onnx") },
                sampleRateHz = 24_000,
                tokensFile = filesByPath.keys.firstOrNull { !it.endsWith(".onnx") },
                entryModel = filesByPath.keys.firstOrNull { it.endsWith(".onnx") },
            ),
    ): ModelPackDescriptor {
        val remoteFiles =
            filesByPath.map { (path, bytes) ->
                ModelPackRemoteFile(
                    relativePath = path,
                    downloadUrl = "$baseUrl/$path",
                    sizeBytes = bytes.size.toLong(),
                    checksumSha256 = sha256Hex(bytes),
                )
            }
        val totalBytes = remoteFiles.sumOf { it.sizeBytes }
        val bundleDigestInput =
            remoteFiles
                .sortedBy { it.relativePath }
                .joinToString("\n") { "${it.relativePath}:${it.checksumSha256}" }
                .encodeToByteArray()
        return ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Multi-file Speech Pack $id",
            version = "1.0.0",
            sizeBytes = totalBytes,
            checksumSha256 = sha256Hex(bundleDigestInput),
            fileName = id,
            localFileName = id,
            downloadUrl = remoteFiles.firstOrNull()?.downloadUrl.orEmpty(),
            licenseSpdx = "Apache-2.0",
            requiresCustomMirror = false,
            customMirrorNoticeVi = null,
            packRole = role,
            archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
            extractedSizeBytes = totalBytes,
            supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
            remoteFiles = remoteFiles,
            speechManifest = manifest,
        )
    }

    @Test
    fun `MULTI_FILE_MANIFEST downloads nested HF files verifies SHA-256 commits manifest and reconciles`() =
        runTest(StandardTestDispatcher()) {
            val file1 = ByteArray(1536) { (it % 251).toByte() }
            val file2 = ByteArray(2048) { ((it * 7) % 251).toByte() }
            val file3 = """{"vocab": 42}""".encodeToByteArray()
            val files =
                linkedMapOf(
                    "onnx/text_encoder.onnx" to file1,
                    "onnx/vocoder.onnx" to file2,
                    "onnx/unicode_indexer.json" to file3,
                )
            val desc =
                multiFileSpeechDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    filesByPath = files,
                )
            val storage = InMemoryModelPackStoragePort()
            val seenUrls = mutableListOf<String>()
            val transfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        seenUrls.add(request.url)
                        // Simulate HF 302 CDN redirect on the first file
                        if (request.url.endsWith("onnx/text_encoder.onnx") &&
                            request.url.startsWith("https://huggingface.co/")
                        ) {
                            val redirect =
                                SingleHopHeaders(
                                    statusCode = 302,
                                    location = "https://cdn-lfs.hf.co/blob/text_encoder.onnx?sig=ok",
                                )
                            assertFalse(onHeaders(redirect))
                            return SingleHopOutcome.Completed(redirect, 0L)
                        }
                        val payload =
                            when {
                                request.url == "https://cdn-lfs.hf.co/blob/text_encoder.onnx?sig=ok" -> file1
                                else ->
                                    files.entries
                                        .firstOrNull { (path, _) -> request.url.endsWith("/$path") }
                                        ?.value
                            } ?: return SingleHopOutcome.TransportError("Unexpected URL: ${request.url}")
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                        if (onHeaders(headers)) {
                            onChunk(payload, payload.size)
                        }
                        return SingleHopOutcome.Completed(headers, payload.size.toLong())
                    }
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()

                    val installedDir = assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertTrue(installedDir.endsWith(desc.localFileName))
                    assertNull(storage.stagedFiles[desc.localFileName])

                    val committed = assertNotNull(storage.installedDirectories[desc.localFileName])
                    assertTrue(file1.contentEquals(committed["onnx/text_encoder.onnx"]))
                    assertTrue(file2.contentEquals(committed["onnx/vocoder.onnx"]))
                    assertTrue(file3.contentEquals(committed["onnx/unicode_indexer.json"]))
                    assertEquals(
                        desc.checksumSha256,
                        committed[VERIFIED_ARCHIVE_MARKER_FILE]?.decodeToString(),
                    )
                    val writtenManifestRaw =
                        assertNotNull(
                            committed[OnnxSpeechPackManifest.MANIFEST_FILE_NAME],
                        ).decodeToString()
                    assertEquals(
                        desc.speechManifest,
                        OnnxSpeechPackManifest.parseJson(writtenManifestRaw, expectedPackId = desc.id),
                    )
                    assertEquals(4, seenUrls.size) // 1 redirect + 3 file downloads
                    assertIs<PackDownloadOutcome.AlreadyInstalled>(core.modelPacks.downloadPack(desc.id))
                }

                // Cold restart reconciliation preserves MULTI_FILE_MANIFEST via marker and resets if removed
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs + 60_000L),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { restarted ->
                    restarted.modelPacks.reconcileOnStartup()
                    assertNotNull(restarted.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(
                        ModelPackStatus.INSTALLED,
                        restarted.modelPacks.state.value.speechPackItems
                            .single()
                            .status,
                    )

                    storage.installedDirectories.remove(desc.localFileName)
                    restarted.modelPacks.reconcileOnStartup()
                    assertNull(restarted.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(
                        ModelPackStatus.NOT_DOWNLOADED,
                        restarted.modelPacks.state.value.speechPackItems
                            .single()
                            .status,
                    )
                }
            }
        }

    @Test
    fun `MULTI_FILE_MANIFEST resumes skipping verified files Range-resuming partial and resetting corrupt files`() =
        runTest(StandardTestDispatcher()) {
            val file1 = ByteArray(1024) { 11 }
            val file2 = ByteArray(2048) { (it % 199).toByte() }
            val file3 = ByteArray(1024) { 33 }
            val files =
                linkedMapOf(
                    "encoder.onnx" to file1,
                    "decoder.onnx" to file2,
                    "tokens.txt" to file3,
                )
            val desc =
                multiFileSpeechDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    filesByPath = files,
                )
            val storage = InMemoryModelPackStoragePort()
            // Pre-stage:
            // - file1: already 100% downloaded & valid SHA-256 -> MUST skip without HTTP request
            // - file2: partially staged (768 bytes) -> MUST send Range: bytes=768- & resume with HTTP 206
            // - file3: full size but corrupted bytes -> MUST restart cleanly from offset 0 (no Range header)
            val file2Partial = 768
            storage.stagedFiles[desc.localFileName] =
                mutableMapOf(
                    "encoder.onnx" to file1.copyOf(),
                    "decoder.onnx" to file2.copyOfRange(0, file2Partial),
                    "tokens.txt" to ByteArray(file3.size) { 99 },
                )

            val seenRequests = mutableListOf<SingleHopRequest>()
            val transfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        seenRequests.add(request)
                        return when {
                            request.url.endsWith("/decoder.onnx") -> {
                                assertEquals("bytes=$file2Partial-", request.rangeHeader)
                                val tail = file2.copyOfRange(file2Partial, file2.size)
                                val headers =
                                    SingleHopHeaders(
                                        statusCode = 206,
                                        contentRange = "bytes $file2Partial-${file2.size - 1}/${file2.size}",
                                        contentLength = tail.size.toLong(),
                                    )
                                assertTrue(onHeaders(headers))
                                onChunk(tail, tail.size)
                                SingleHopOutcome.Completed(headers, tail.size.toLong())
                            }
                            request.url.endsWith("/tokens.txt") -> {
                                assertNull(request.rangeHeader)
                                val headers = SingleHopHeaders(statusCode = 200, contentLength = file3.size.toLong())
                                assertTrue(onHeaders(headers))
                                onChunk(file3, file3.size)
                                SingleHopOutcome.Completed(headers, file3.size.toLong())
                            }
                            else -> SingleHopOutcome.TransportError("Unexpected request: ${request.url}")
                        }
                    }
                }

            // Storage guard subtracts already-staged bytes (file1 + file2Partial + file3 = 2816 bytes)
            val alreadyStagedBytes = (file1.size + file2Partial + file3.size).toLong()
            val requiredToResume = desc.requiredFreeBytesForResume(alreadyStagedBytes)
            storage.freeBytes = requiredToResume - 1L

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    val storagePrompt =
                        assertIs<PackDownloadOutcome.PromptRequired>(core.modelPacks.downloadPack(desc.id))
                    assertIs<PackPrompt.InsufficientStorage>(storagePrompt.prompt)

                    storage.freeBytes = requiredToResume
                    val started = assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    assertEquals(alreadyStagedBytes, started.resumeOffsetBytes)
                    advanceUntilIdle()

                    assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(2, seenRequests.size)
                    assertTrue(seenRequests.none { it.url.endsWith("/encoder.onnx") })
                    val committed = assertNotNull(storage.installedDirectories[desc.localFileName])
                    assertTrue(file1.contentEquals(committed["encoder.onnx"]))
                    assertTrue(file2.contentEquals(committed["decoder.onnx"]))
                    assertTrue(file3.contentEquals(committed["tokens.txt"]))
                }
            }
        }

    @Test
    fun `MULTI_FILE_MANIFEST supports mirror rewrite and fails closed on mismatch or bad manifest`() =
        runTest(StandardTestDispatcher()) {
            val goodEncoder = ByteArray(1024) { 4 }
            val goodTokens = "a 1\n".encodeToByteArray()
            val desc =
                multiFileSpeechDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    filesByPath =
                        linkedMapOf(
                            "base-encoder.int8.onnx" to goodEncoder,
                            "base-tokens.txt" to goodTokens,
                        ),
                )

            // 1. Custom mirror rewrites each remote file to <mirrorBase>/<packId>/<relativePath>
            val mirrorStorage = InMemoryModelPackStoragePort()
            val mirroredUrls = mutableListOf<String>()
            val mirrorTransfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        mirroredUrls.add(request.url)
                        val payload =
                            when (request.url) {
                                "https://mirror.wordway.test/onnx/${desc.id}/base-encoder.int8.onnx" -> goodEncoder
                                "https://mirror.wordway.test/onnx/${desc.id}/base-tokens.txt" -> goodTokens
                                else -> return SingleHopOutcome.TransportError("Unexpected URL: ${request.url}")
                            }
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                        if (onHeaders(headers)) onChunk(payload, payload.size)
                        return SingleHopOutcome.Completed(headers, payload.size.toLong())
                    }
                }
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = mirrorTransfer,
                    modelPackStoragePort = mirrorStorage,
                    modelPackMirrorBaseUrl = "https://mirror.wordway.test/onnx/",
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(
                        listOf(
                            "https://mirror.wordway.test/onnx/${desc.id}/base-encoder.int8.onnx",
                            "https://mirror.wordway.test/onnx/${desc.id}/base-tokens.txt",
                        ),
                        mirroredUrls,
                    )
                }
            }

            // 2. Per-file SHA-256 mismatch marks FAILED, deletes staging files, resets progress to 0
            val corruptStorage = InMemoryModelPackStoragePort()
            val corruptTransfer =
                staticTransferPort(
                    mapOf(
                        "base-encoder.int8.onnx" to goodEncoder,
                        "base-tokens.txt" to "CORRUPTED".encodeToByteArray().copyOf(goodTokens.size),
                    ),
                )
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = corruptTransfer,
                    modelPackStoragePort = corruptStorage,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()
                    assertNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertNull(corruptStorage.stagedFiles[desc.localFileName])
                    val failedStage =
                        assertIs<PackStage.Failed>(
                            core.modelPacks.state.value.speechPackItems
                                .single()
                                .stage,
                        )
                    assertEquals(0L, failedStage.downloadedBytes)
                    assertTrue(failedStage.messageVi.contains("SHA-256"))
                }
            }

            // 3. Missing speechManifest fails closed before starting network I/O
            val missingManifestDesc = desc.copy(speechManifest = null)
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = corruptTransfer,
                    modelPackStoragePort = InMemoryModelPackStoragePort(),
                    modelPackCatalogDescriptors = listOf(missingManifestDesc),
                    sessionScope = this,
                ).use { core ->
                    val outcome =
                        assertIs<PackDownloadOutcome.Failed>(
                            core.modelPacks.downloadPack(missingManifestDesc.id),
                        )
                    assertTrue(outcome.messageVi.contains("manifest"))
                }
            }

            // 4. Path-traversal remoteFiles entry fails closed before any network I/O
            val traversalDesc =
                desc.copy(
                    remoteFiles =
                        listOf(
                            ModelPackRemoteFile(
                                relativePath = "../escape.onnx",
                                downloadUrl = "https://huggingface.co/wordway-test/escape.onnx",
                                sizeBytes = 128L,
                                checksumSha256 = "a".repeat(64),
                            ),
                        ),
                )
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = corruptTransfer,
                    modelPackStoragePort = InMemoryModelPackStoragePort(),
                    modelPackCatalogDescriptors = listOf(traversalDesc),
                    sessionScope = this,
                ).use { core ->
                    val outcome =
                        assertIs<PackDownloadOutcome.Failed>(
                            core.modelPacks.downloadPack(traversalDesc.id),
                        )
                    assertTrue(outcome.messageVi.contains("Đường dẫn"))
                }
            }

            // 5. HTTP 416 on file 2 retries only file 2 from offset 0 while keeping verified file 1 intact
            val storage416 = InMemoryModelPackStoragePort()
            storage416.stagedFiles[desc.localFileName] =
                mutableMapOf(
                    "base-encoder.int8.onnx" to goodEncoder.copyOf(),
                    "base-tokens.txt" to byteArrayOf(1, 2),
                )
            val seen416Requests = mutableListOf<SingleHopRequest>()
            val transfer416 =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        seen416Requests.add(request)
                        return if (request.rangeHeader != null) {
                            val h = SingleHopHeaders(statusCode = 416)
                            onHeaders(h)
                            SingleHopOutcome.Completed(h, 0L)
                        } else {
                            val h = SingleHopHeaders(statusCode = 200, contentLength = goodTokens.size.toLong())
                            if (onHeaders(h)) onChunk(goodTokens, goodTokens.size)
                            SingleHopOutcome.Completed(h, goodTokens.size.toLong())
                        }
                    }
                }
            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer416,
                    modelPackStoragePort = storage416,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()
                    assertNotNull(core.modelPacks.installedDirectoryPath(desc.id))
                    assertEquals(2, seen416Requests.size)
                    assertEquals("bytes=2-", seen416Requests[0].rangeHeader)
                    assertNull(seen416Requests[1].rangeHeader)
                    assertTrue(seen416Requests.all { it.url.endsWith("/base-tokens.txt") })
                }
            }
        }
}
