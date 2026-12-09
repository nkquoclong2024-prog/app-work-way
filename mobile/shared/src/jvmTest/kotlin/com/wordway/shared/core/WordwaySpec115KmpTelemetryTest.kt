package com.wordway.shared.core

import com.wordway.shared.core.packs.InMemoryModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.PackDownloadOutcome
import com.wordway.shared.core.packs.PackPauseOutcome
import com.wordway.shared.core.packs.PackStage
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import com.wordway.shared.core.packs.downloadPercent
import com.wordway.shared.core.packs.downloadProgressFraction
import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.security.MessageDigest
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WordwaySpec115KmpTelemetryTest {
    private val baseUtcMs = 1_797_100_000_000L

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }

    private fun multiFileDescriptor(
        id: String,
        role: ModelPackRole,
        filesByPath: Map<String, ByteArray>,
    ): ModelPackDescriptor {
        val baseUrl = "https://huggingface.co/wordway-test/$id/resolve/main"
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
        val bundleDigest =
            sha256Hex(
                remoteFiles
                    .sortedBy { it.relativePath }
                    .joinToString("\n") { "${it.relativePath}:${it.checksumSha256}" }
                    .encodeToByteArray(),
            )
        return ModelPackDescriptor(
            id = id,
            tier = ModelPackTier.TARGET_LANGUAGE,
            targetLanguage = null,
            displayName = "Speech Pack $id",
            version = "1.0.0",
            sizeBytes = totalBytes,
            checksumSha256 = bundleDigest,
            fileName = id,
            localFileName = id,
            downloadUrl = remoteFiles.first().downloadUrl,
            licenseSpdx = "OpenRAIL-M",
            requiresCustomMirror = false,
            packRole = role,
            archiveFormat = ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
            extractedSizeBytes = totalBytes,
            supportedLanguages = setOf(LanguageCode.VI, LanguageCode.EN),
            remoteFiles = remoteFiles,
            speechManifest =
                OnnxSpeechPackManifest(
                    packId = id,
                    onnxFiles = filesByPath.keys.filter { it.endsWith(".onnx") },
                    sampleRateHz = 44_100,
                    tokensFile = filesByPath.keys.firstOrNull { !it.endsWith(".onnx") },
                    entryModel = filesByPath.keys.firstOrNull { it.endsWith(".onnx") },
                ),
        )
    }

    @Test
    fun `downloadPercent floors incomplete transfers at 99 and hits 100 only at full size`() {
        assertEquals(0, downloadPercent(0L, 0L))
        assertEquals(0, downloadPercent(50L, 0L))
        assertEquals(0, downloadPercent(50L, -10L))
        assertEquals(0, downloadPercent(0L, 100L))
        assertEquals(0, downloadPercent(-5L, 100L))
        assertEquals(0, downloadPercent(1L, 398_944_996L))
        assertEquals(50, downloadPercent(50L, 100L))

        // Regression from real-device Supertonic 3 resume (379.6 MB / 380.5 MB must be 99%, never 100%)
        assertEquals(99, downloadPercent(398_083_526L, 398_944_996L))
        assertEquals(99, downloadPercent(398_944_995L, 398_944_996L))
        assertEquals(100, downloadPercent(398_944_996L, 398_944_996L))
        assertEquals(100, downloadPercent(400_000_000L, 398_944_996L))

        // Overflow safety on very large Long values
        assertEquals(99, downloadPercent(Long.MAX_VALUE - 1L, Long.MAX_VALUE))
        assertEquals(100, downloadPercent(Long.MAX_VALUE, Long.MAX_VALUE))

        // Progress fraction never rounds incomplete transfers up to 1.0f
        assertEquals(0f, downloadProgressFraction(0L, 398_944_996L))
        assertEquals(0f, downloadProgressFraction(10L, 0L))
        assertTrue(downloadProgressFraction(398_083_526L, 398_944_996L) < 1f)
        assertTrue(downloadProgressFraction(398_944_995L, 398_944_996L) < 1f)
        assertEquals(1f, downloadProgressFraction(398_944_996L, 398_944_996L))
    }

    @Test
    fun `multi-file resume emits live verification status keeps 99 percent and clears on install`() =
        runTest(StandardTestDispatcher()) {
            val file1 = ByteArray(9_980) { (it % 251).toByte() }
            val file2 = ByteArray(10) { (it + 1).toByte() }
            val file3 = ByteArray(10) { (it + 21).toByte() }
            val files =
                linkedMapOf(
                    "onnx/text_encoder.onnx" to file1,
                    "onnx/vocoder.onnx" to file2,
                    "onnx/tts.json" to file3,
                )
            val desc =
                multiFileDescriptor(
                    id = ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                    role = ModelPackRole.SPEECH_TTS,
                    filesByPath = files,
                )

            lateinit var coreRef: WordwayCore
            val hashSnapshots = mutableListOf<Pair<String, ModelPackItemUi>>()
            var streamingSnapshot: ModelPackItemUi? = null
            var commitSnapshot: ModelPackItemUi? = null

            val storage =
                object : InMemoryModelPackStoragePort() {
                    override fun computeStagedFileSha256Hex(
                        descriptor: ModelPackDescriptor,
                        relativePath: String,
                        cancellation: TransferCancellationToken,
                    ): String? {
                        val item =
                            coreRef.modelPacks.state.value.speechPackItems
                                .single { it.descriptor.id == descriptor.id }
                        hashSnapshots.add(relativePath to item)
                        return super.computeStagedFileSha256Hex(descriptor, relativePath, cancellation)
                    }

                    override fun atomicCommitStagedDirectory(
                        descriptor: ModelPackDescriptor,
                        manifestJson: String,
                        verifiedBundleSha256: String,
                    ): String {
                        commitSnapshot =
                            coreRef.modelPacks.state.value.speechPackItems
                                .single { it.descriptor.id == descriptor.id }
                        return super.atomicCommitStagedDirectory(descriptor, manifestJson, verifiedBundleSha256)
                    }
                }
            // Pre-stage 9,990 / 10,000 bytes (99.9%) so percent must stay 99% during staged checks
            storage.stagedFiles[desc.localFileName] =
                mutableMapOf(
                    "onnx/text_encoder.onnx" to file1.copyOf(),
                    "onnx/vocoder.onnx" to file2.copyOf(),
                )

            val transfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        streamingSnapshot =
                            coreRef.modelPacks.state.value.speechPackItems
                                .single { it.descriptor.id == desc.id }
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = file3.size.toLong())
                        if (onHeaders(headers)) {
                            onChunk(file3, file3.size)
                        }
                        return SingleHopOutcome.Completed(headers, file3.size.toLong())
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
                    coreRef = core
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()

                    assertEquals(3, hashSnapshots.size)

                    val (path1, snap1) = hashSnapshots[0]
                    assertEquals("onnx/text_encoder.onnx", path1)
                    assertEquals(99, snap1.percent)
                    assertTrue(snap1.progressFraction < 1f)
                    assertEquals("Đang kiểm tra tệp đã tải (1/3)...", snap1.statusDetailVi)
                    assertEquals(
                        "Đang kiểm tra tệp đã tải (1/3)...",
                        assertIs<PackStage.Downloading>(snap1.stage).statusDetailVi,
                    )

                    val (path2, snap2) = hashSnapshots[1]
                    assertEquals("onnx/vocoder.onnx", path2)
                    assertEquals(99, snap2.percent)
                    assertEquals("Đang kiểm tra tệp đã tải (2/3)...", snap2.statusDetailVi)

                    val duringStream = assertNotNull(streamingSnapshot)
                    assertEquals(99, duringStream.percent)
                    assertNull(duringStream.statusDetailVi)
                    assertNull(assertIs<PackStage.Downloading>(duringStream.stage).statusDetailVi)

                    val (path3, snap3) = hashSnapshots[2]
                    assertEquals("onnx/tts.json", path3)
                    assertEquals("Đang xác minh tệp (3/3)...", snap3.statusDetailVi)

                    val duringCommit = assertNotNull(commitSnapshot)
                    assertEquals(100, duringCommit.percent)
                    assertEquals("Đang hoàn tất cài đặt gói...", duringCommit.statusDetailVi)
                    assertEquals(
                        "Đang hoàn tất cài đặt gói...",
                        assertIs<PackStage.Verifying>(duringCommit.stage).statusDetailVi,
                    )

                    val finalItem =
                        core.modelPacks.state.value.speechPackItems
                            .single { it.descriptor.id == desc.id }
                    assertIs<PackStage.Installed>(finalItem.stage)
                    assertEquals(100, finalItem.percent)
                    assertEquals(1f, finalItem.progressFraction)
                    assertNull(finalItem.statusDetailVi)
                }
            }
        }

    @Test
    fun `multi-file statusDetailVi clears when falling back to HTTP pausing or failing`() =
        runTest(StandardTestDispatcher()) {
            val file1 = ByteArray(1024) { 7 }
            val file2 = ByteArray(512) { 19 }
            val desc =
                multiFileDescriptor(
                    id = ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                    role = ModelPackRole.SPEECH_ASR,
                    filesByPath =
                        linkedMapOf(
                            "encoder.onnx" to file1,
                            "tokens.txt" to file2,
                        ),
                )

            // 1. Corrupt pre-staged file1 falls back to HTTP with statusDetailVi cleared, then fails on bad file2
            lateinit var coreRef: WordwayCore
            var statusDuringRedownload: String? = "NOT_CAPTURED"
            val storage = InMemoryModelPackStoragePort()
            storage.stagedFiles[desc.localFileName] =
                mutableMapOf(
                    "encoder.onnx" to ByteArray(file1.size) { 99 },
                )
            val transfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        if (request.url.endsWith("/encoder.onnx")) {
                            statusDuringRedownload =
                                coreRef.modelPacks.state.value.speechPackItems
                                    .single()
                                    .statusDetailVi
                            val headers = SingleHopHeaders(statusCode = 200, contentLength = file1.size.toLong())
                            if (onHeaders(headers)) onChunk(file1, file1.size)
                            return SingleHopOutcome.Completed(headers, file1.size.toLong())
                        }
                        val badFile2 = ByteArray(file2.size) { 88 }
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = badFile2.size.toLong())
                        if (onHeaders(headers)) onChunk(badFile2, badFile2.size)
                        return SingleHopOutcome.Completed(headers, badFile2.size.toLong())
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
                    coreRef = core
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()

                    assertNull(statusDuringRedownload)
                    val failedItem =
                        core.modelPacks.state.value.speechPackItems
                            .single()
                    assertIs<PackStage.Failed>(failedItem.stage)
                    assertNull(failedItem.statusDetailVi)
                }
            }

            // 2. Pausing while staged file check is active clears statusDetailVi on Paused state
            lateinit var pauseCoreRef: WordwayCore
            val pauseStorage =
                object : InMemoryModelPackStoragePort() {
                    override fun computeStagedFileSha256Hex(
                        descriptor: ModelPackDescriptor,
                        relativePath: String,
                        cancellation: TransferCancellationToken,
                    ): String? {
                        val beforePause =
                            pauseCoreRef.modelPacks.state.value.speechPackItems
                                .single()
                        assertEquals("Đang kiểm tra tệp đã tải (1/2)...", beforePause.statusDetailVi)
                        assertIs<PackPauseOutcome.Paused>(pauseCoreRef.modelPacks.pauseDownload(descriptor.id))
                        return null
                    }
                }
            pauseStorage.stagedFiles[desc.localFileName] =
                mutableMapOf("encoder.onnx" to file1.copyOf())

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = pauseStorage,
                    modelPackCatalogDescriptors = listOf(desc),
                    sessionScope = this,
                ).use { core ->
                    pauseCoreRef = core
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                    advanceUntilIdle()

                    val pausedItem =
                        core.modelPacks.state.value.speechPackItems
                            .single()
                    assertIs<PackStage.Paused>(pausedItem.stage)
                    assertNull(pausedItem.statusDetailVi)
                }
            }
        }

    @Test
    fun `speech pack subtitles omit duplicated size and license suffixes`() {
        val supertonic =
            WordwayDisplayLabels.offlinePackFriendlySubtitleVi(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
            )
        val zipformer =
            WordwayDisplayLabels.offlinePackFriendlySubtitleVi(
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
            )
        val whisper =
            WordwayDisplayLabels.offlinePackFriendlySubtitleVi(
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            )

        assertEquals(
            "Phát âm ngoại tuyến 5 ngôn ngữ (Việt, Anh, Nhật, Hàn, Pháp; tiếng Trung dùng giọng hệ thống)",
            supertonic,
        )
        assertEquals(
            "Nhận dạng câu hỏi tiếng Việt nhanh và nhẹ khi ngoại tuyến",
            zipformer,
        )
        assertEquals(
            "Nhận dạng phát âm 6 ngôn ngữ cho Lượt hỏi và Kiểm tra nhận từ",
            whisper,
        )

        listOf(supertonic, zipformer, whisper).forEach { subtitle ->
            assertFalse(subtitle.contains("MB", ignoreCase = true), "Unexpected size in: $subtitle")
            assertFalse(subtitle.contains("OpenRAIL", ignoreCase = true), "Unexpected license in: $subtitle")
            assertFalse(subtitle.contains("Apache", ignoreCase = true), "Unexpected license in: $subtitle")
            assertFalse(subtitle.contains("MIT"), "Unexpected license in: $subtitle")
            assertFalse(subtitle.contains("~"), "Unexpected approx size in: $subtitle")
        }
    }
}
