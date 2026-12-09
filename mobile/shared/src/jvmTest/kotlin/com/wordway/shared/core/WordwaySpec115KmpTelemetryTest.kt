package com.wordway.shared.core

import com.wordway.shared.contracts.CardCandidate
import com.wordway.shared.contracts.CardExample
import com.wordway.shared.contracts.Difficulty
import com.wordway.shared.contracts.PartOfSpeech
import com.wordway.shared.contracts.ResponseSegment
import com.wordway.shared.contracts.TargetLanguageCode
import com.wordway.shared.core.packs.InMemoryModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackItemUi
import com.wordway.shared.core.packs.ModelPackRemoteFile
import com.wordway.shared.core.packs.ModelPackRole
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.OfflineSetupBannerState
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
        val speechPackIds =
            listOf(
                ModelPackCatalog.SPEECH_TTS_SUPERTONIC3_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_ZIPFORMER_VI_PACK_ID,
                ModelPackCatalog.SPEECH_ASR_WHISPER_BASE_PACK_ID,
            )
        val subtitles = speechPackIds.map { WordwayDisplayLabels.offlinePackFriendlySubtitleVi(it) }

        assertEquals(speechPackIds.size, subtitles.toSet().size, "Each speech pack should have a distinct subtitle")
        val forbiddenTokens = listOf("MB", "GB", "KB", "OpenRAIL", "Apache", "MIT", "~")
        subtitles.forEach { subtitle ->
            assertTrue(subtitle.trim().length >= 20, "Subtitle should describe pack purpose in Vietnamese: $subtitle")
            forbiddenTokens.forEach { token ->
                val ignoreCase = token != "MIT"
                assertFalse(
                    subtitle.contains(token, ignoreCase = ignoreCase),
                    "Unexpected size/license token '$token' in subtitle: $subtitle",
                )
            }
        }
    }

    @Test
    fun `offlineSetupBanner propagates Downloading and Verifying statusDetailVi during multi-file staged resume`() =
        runTest(StandardTestDispatcher()) {
            val file1 = ByteArray(4_000) { (it % 199).toByte() }
            val file2 = ByteArray(1_000) { (it + 5).toByte() }
            val baseDesc =
                multiFileDescriptor(
                    id = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
                    role = ModelPackRole.CORE_LLM,
                    filesByPath =
                        linkedMapOf(
                            "core/weights.bin" to file1,
                            "core/config.json" to file2,
                        ),
                )
            val coreDesc = baseDesc.copy(tier = ModelPackTier.CORE_OFFLINE, speechManifest = null)

            lateinit var coreRef: WordwayCore
            val downloadingBannerSnapshots = mutableListOf<OfflineSetupBannerState.Downloading>()
            var verifyingBannerSnapshot: OfflineSetupBannerState.Verifying? = null

            val storage =
                object : InMemoryModelPackStoragePort() {
                    override fun computeStagedFileSha256Hex(
                        descriptor: ModelPackDescriptor,
                        relativePath: String,
                        cancellation: TransferCancellationToken,
                    ): String? {
                        val banner = coreRef.modelPacks.state.value.offlineSetupBanner
                        if (banner is OfflineSetupBannerState.Downloading) {
                            downloadingBannerSnapshots.add(banner)
                        }
                        return super.computeStagedFileSha256Hex(descriptor, relativePath, cancellation)
                    }

                    override fun atomicCommitStagedDirectory(
                        descriptor: ModelPackDescriptor,
                        manifestJson: String,
                        verifiedBundleSha256: String,
                    ): String {
                        val banner = coreRef.modelPacks.state.value.offlineSetupBanner
                        verifyingBannerSnapshot = assertIs<OfflineSetupBannerState.Verifying>(banner)
                        return super.atomicCommitStagedDirectory(descriptor, manifestJson, verifiedBundleSha256)
                    }
                }
            storage.stagedFiles[coreDesc.localFileName] =
                mutableMapOf("core/weights.bin" to file1.copyOf())

            val transfer =
                object : ModelPackTransferPort {
                    override fun isOnWifi(): Boolean = true

                    override suspend fun executeSingleHop(
                        request: SingleHopRequest,
                        cancellation: TransferCancellationToken,
                        onHeaders: (SingleHopHeaders) -> Boolean,
                        onChunk: (buffer: ByteArray, length: Int) -> Unit,
                    ): SingleHopOutcome {
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = file2.size.toLong())
                        if (onHeaders(headers)) {
                            onChunk(file2, file2.size)
                        }
                        return SingleHopOutcome.Completed(headers, file2.size.toLong())
                    }
                }

            createInMemorySqlDriver().use { driver ->
                WordwayCore(
                    driver = driver,
                    clock = FakeClock(utcMs = baseUtcMs),
                    modelPackTransferPort = transfer,
                    modelPackStoragePort = storage,
                    modelPackCatalogDescriptors = listOf(coreDesc),
                    sessionScope = this,
                ).use { core ->
                    coreRef = core
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(coreDesc.id))
                    advanceUntilIdle()

                    assertEquals(2, downloadingBannerSnapshots.size)
                    assertEquals(
                        "Đang kiểm tra tệp đã tải (1/2)...",
                        downloadingBannerSnapshots[0].statusDetailVi,
                    )
                    assertEquals(
                        "Đang xác minh tệp (2/2)...",
                        downloadingBannerSnapshots[1].statusDetailVi,
                    )
                    val verifyingBanner = assertNotNull(verifyingBannerSnapshot)
                    assertEquals("Đang hoàn tất cài đặt gói...", verifyingBanner.statusDetailVi)
                    assertEquals(
                        OfflineSetupBannerState.Hidden,
                        core.modelPacks.state.value.offlineSetupBanner,
                    )
                }
            }
        }

    @Test
    fun `buildDedupedAskNote strips inline examples and introducers while keeping nuance`() {
        val candidate =
            CardCandidate(
                term = "laptop",
                canonicalTerm = "laptop",
                partOfSpeech = PartOfSpeech.NOUN,
                sense = "máy tính xách tay",
                phonetic = "/ˈlæp.tɑːp/",
                example =
                    CardExample(
                        target = "I bring my laptop to work every day.",
                        native = "Tôi mang máy tính xách tay đi làm mỗi ngày.",
                    ),
                topic = "Công việc",
                difficulty = Difficulty.A2,
                targetLanguage = TargetLanguageCode.EN,
                nativeLanguage = LanguageCode.VI,
            )

        // 1. Pure echo of term + sense + example is suppressed completely
        val pureEchoSegments =
            listOf(
                ResponseSegment(0, LanguageCode.VI, "Đây là"),
                ResponseSegment(1, LanguageCode.EN, "laptop"),
                ResponseSegment(2, LanguageCode.VI, "— máy tính xách tay. Ví dụ:"),
                ResponseSegment(3, LanguageCode.EN, "I bring my laptop to work every day."),
                ResponseSegment(4, LanguageCode.VI, "(Tôi mang máy tính xách tay đi làm mỗi ngày.)"),
            )
        assertNull(WordwayUiTextFormatters.buildDedupedAskNote(pureEchoSegments, candidate))

        // 2. Pure term/sense-only segments are suppressed
        assertNull(
            WordwayUiTextFormatters.buildDedupedAskNote(
                listOf(
                    ResponseSegment(0, LanguageCode.EN, "laptop"),
                    ResponseSegment(1, LanguageCode.VI, "máy tính xách tay"),
                ),
                candidate,
            ),
        )

        // 3. Inline example with "Ví dụ:" + trailing nuance preserves both explanatory sentences
        val richSegments =
            listOf(
                ResponseSegment(
                    0,
                    LanguageCode.VI,
                    "Từ laptop dùng rất phổ biến trong giao tiếp hằng ngày cho máy tính gọn nhẹ. Ví dụ:",
                ),
                ResponseSegment(1, LanguageCode.EN, "I bring my laptop to work every day."),
                ResponseSegment(2, LanguageCode.VI, "(Tôi mang máy tính xách tay đi làm mỗi ngày.)"),
                ResponseSegment(3, LanguageCode.VI, "Người bản xứ ít khi nói portable computer."),
            )
        assertEquals(
            "Từ laptop dùng rất phổ biến trong giao tiếp hằng ngày cho máy tính gọn nhẹ. " +
                "Người bản xứ ít khi nói portable computer.",
            WordwayUiTextFormatters.buildDedupedAskNote(richSegments, candidate),
        )

        // 4. Inline example with "Ví dụ " (space, no colon) and different casing/punctuation strips cleanly
        val spaceIntroSegments =
            listOf(
                ResponseSegment(
                    0,
                    LanguageCode.VI,
                    "Dùng cho máy tính gọn nhẹ dễ mang theo. Ví dụ i bring my laptop to work every day - " +
                        "tôi mang máy tính xách tay đi làm mỗi ngày",
                ),
            )
        val cleanedSpaceIntro = WordwayUiTextFormatters.buildDedupedAskNote(spaceIntroSegments, candidate)
        assertEquals("Dùng cho máy tính gọn nhẹ dễ mang theo.", cleanedSpaceIntro)

        // 5. Standalone dangling "Ví dụ:" and "Ví dụ" segments leave zero trailing introducer
        val danglingColonSegments =
            listOf(
                ResponseSegment(0, LanguageCode.VI, "Thường dùng trong môi trường công sở và học tập."),
                ResponseSegment(1, LanguageCode.VI, "Ví dụ:"),
            )
        assertEquals(
            "Thường dùng trong môi trường công sở và học tập.",
            WordwayUiTextFormatters.buildDedupedAskNote(danglingColonSegments, candidate),
        )

        val danglingBareSegments =
            listOf(
                ResponseSegment(0, LanguageCode.VI, "Thường dùng trong môi trường công sở và học tập. Ví dụ "),
            )
        assertEquals(
            "Thường dùng trong môi trường công sở và học tập.",
            WordwayUiTextFormatters.buildDedupedAskNote(danglingBareSegments, candidate),
        )
    }

    @Test
    fun `monogramInitialFor skips leading punctuation and whitespace with W fallback`() {
        assertEquals("C", WordwayUiTextFormatters.monogramInitialFor("\"cốc\""))
        assertEquals("B", WordwayUiTextFormatters.monogramInitialFor("— book"))
        assertEquals("Ổ", WordwayUiTextFormatters.monogramInitialFor("  ổ bánh mì"))
        assertEquals("C", WordwayUiTextFormatters.monogramInitialFor("coffee cup"))
        assertEquals("3", WordwayUiTextFormatters.monogramInitialFor("  3D printer"))
        assertEquals("W", WordwayUiTextFormatters.monogramInitialFor("   "))
        assertEquals("W", WordwayUiTextFormatters.monogramInitialFor(""))
        assertEquals("W", WordwayUiTextFormatters.monogramInitialFor("\"—\""))
    }

    @Test
    fun `formatPackDownloadStatusVi and formatPackVerifyStatusVi prefer non-blank statusDetailVi`() {
        val stagedCheck =
            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                statusDetailVi = "Đang kiểm tra tệp đã tải (4/8)...",
                speedBytesPerSec = 0L,
                etaSeconds = null,
            )
        assertEquals("Đang kiểm tra tệp đã tải (4/8)...", stagedCheck)

        val connecting =
            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                statusDetailVi = "   ",
                speedBytesPerSec = 0L,
                etaSeconds = 30L,
            )
        assertEquals("Đang kết nối...", connecting)

        val activeTransfer =
            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                statusDetailVi = null,
                speedBytesPerSec = 5_242_880L,
                etaSeconds = 42L,
            )
        assertTrue(activeTransfer.contains("MB/s"), "Expected speed label, got: $activeTransfer")
        assertTrue(activeTransfer.contains("còn 42s"), "Expected ETA suffix, got: $activeTransfer")

        val speedOnly =
            WordwayUiTextFormatters.formatPackDownloadStatusVi(
                statusDetailVi = null,
                speedBytesPerSec = 5_242_880L,
                etaSeconds = null,
            )
        assertEquals("5.0 MB/s", speedOnly)

        assertEquals(
            "Đang xác minh tệp (5/8)...",
            WordwayUiTextFormatters.formatPackVerifyStatusVi("  Đang xác minh tệp (5/8)... "),
        )
        assertEquals(
            "Đang xác minh tính toàn vẹn tệp...",
            WordwayUiTextFormatters.formatPackVerifyStatusVi(null),
        )
        assertEquals(
            "Đang xác minh tính toàn vẹn tệp...",
            WordwayUiTextFormatters.formatPackVerifyStatusVi("   "),
        )
    }
}
