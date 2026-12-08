package com.wordway.shared.core.packs

import com.wordway.shared.core.CorePackActivationOutcome
import com.wordway.shared.core.CountingSqlDriver
import com.wordway.shared.core.FakeClock
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.ProcessingMode
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.db.createInMemorySqlDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ModelPacksModuleTest {
    private val baseUtcMs = 1_796_600_000_000L

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }

    private fun testDescriptor(
        id: String = ModelPackCatalog.CORE_OFFLINE_PACK_ID,
        payload: ByteArray,
        downloadUrl: String = "https://models.wordway.test/files/$id.litertlm",
        tier: ModelPackTier = ModelPackTier.CORE_OFFLINE,
    ): ModelPackDescriptor =
        ModelPackDescriptor(
            id = id,
            tier = tier,
            targetLanguage = null,
            displayName = "Test Pack $id",
            version = "1.0.0",
            sizeBytes = payload.size.toLong(),
            checksumSha256 = sha256Hex(payload),
            fileName = "$id.litertlm",
            localFileName = "$id.litertlm",
            downloadUrl = downloadUrl,
        )

    private open class InMemoryModelPackStoragePort(
        var freeBytes: Long = 10L * 1024L * 1024L * 1024L,
    ) : ModelPackStoragePort {
        val installedFiles = mutableMapOf<String, ByteArray>()
        val partFiles = mutableMapOf<String, ByteArray>()

        override fun freeStorageBytes(): Long = freeBytes

        override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan {
            val installedIds = mutableSetOf<String>()
            val partials = mutableMapOf<String, Long>()
            for (desc in descriptors) {
                val installed = installedFiles[desc.localFileName]
                if (installed != null && installed.isNotEmpty()) {
                    installedIds.add(desc.id)
                } else {
                    val part = partFiles[desc.localFileName]
                    if (part != null && part.isNotEmpty()) {
                        partials[desc.id] = part.size.toLong()
                    }
                }
            }
            return ModelPackDiskScan(installedPackIds = installedIds, partialBytesByPackId = partials)
        }

        override fun partFileSize(descriptor: ModelPackDescriptor): Long =
            partFiles[descriptor.localFileName]?.size?.toLong() ?: 0L

        override fun installedFilePath(descriptor: ModelPackDescriptor): String? =
            if (installedFiles[descriptor.localFileName]?.isNotEmpty() == true) {
                "/virtual/model_packs/${descriptor.localFileName}"
            } else {
                null
            }

        override fun openPartWriter(
            descriptor: ModelPackDescriptor,
            startOffset: Long,
        ): PartFileWriter {
            val existing = partFiles[descriptor.localFileName] ?: ByteArray(0)
            val prefixLen = startOffset.toInt().coerceIn(0, existing.size)
            val out = ByteArrayOutputStream()
            if (prefixLen > 0) {
                out.write(existing, 0, prefixLen)
            }
            return object : PartFileWriter {
                override fun write(
                    bytes: ByteArray,
                    offset: Int,
                    length: Int,
                ) {
                    out.write(bytes, offset, length)
                    partFiles[descriptor.localFileName] = out.toByteArray()
                }

                override fun sync() {
                    partFiles[descriptor.localFileName] = out.toByteArray()
                }

                override fun close() {
                    partFiles[descriptor.localFileName] = out.toByteArray()
                }
            }
        }

        override fun computeSha256Hex(
            descriptor: ModelPackDescriptor,
            fromPartFile: Boolean,
            cancellation: TransferCancellationToken,
        ): String? {
            if (cancellation.isCancelled) return null
            val data =
                if (fromPartFile) {
                    partFiles[descriptor.localFileName]
                } else {
                    installedFiles[descriptor.localFileName]
                } ?: return null
            return MessageDigest
                .getInstance("SHA-256")
                .digest(data)
                .joinToString("") { b -> "%02x".format(Locale.US, b) }
        }

        override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
            val part =
                requireNotNull(partFiles.remove(descriptor.localFileName)) {
                    "Missing part file for ${descriptor.localFileName}"
                }
            installedFiles[descriptor.localFileName] = part
            return "/virtual/model_packs/${descriptor.localFileName}"
        }

        override fun deletePackFiles(
            descriptor: ModelPackDescriptor,
            deleteInstalled: Boolean,
            deletePart: Boolean,
        ) {
            if (deleteInstalled) installedFiles.remove(descriptor.localFileName)
            if (deletePart) partFiles.remove(descriptor.localFileName)
        }
    }

    private class FakeModelPackTransferPort(
        var wifi: Boolean = true,
        private val handler: suspend (
            request: SingleHopRequest,
            cancellation: TransferCancellationToken,
            onHeaders: (SingleHopHeaders) -> Boolean,
            onChunk: (ByteArray, Int) -> Unit,
        ) -> SingleHopOutcome,
    ) : ModelPackTransferPort {
        val seenRequests = mutableListOf<SingleHopRequest>()

        override fun isOnWifi(): Boolean = wifi

        override suspend fun executeSingleHop(
            request: SingleHopRequest,
            cancellation: TransferCancellationToken,
            onHeaders: (SingleHopHeaders) -> Boolean,
            onChunk: (buffer: ByteArray, length: Int) -> Unit,
        ): SingleHopOutcome {
            seenRequests.add(request)
            return handler(request, cancellation, onHeaders, onChunk)
        }
    }

    private class FakeModelPackBenchmarkPort(
        private val capabilities: DeviceCapabilities? =
            DeviceCapabilities(
                os = PlatformOs.ANDROID,
                totalRamMb = 6144,
                availableMemoryMb = 3000,
                freeStorageMb = 8192,
                hasNpuOrNeuralEngine = false,
                osMajorVersion = 33,
            ),
        private val onRun: suspend (packId: String, installedPath: String) -> OfflineBenchmarkMetrics?,
    ) : ModelPackBenchmarkPort {
        var runCount: Int = 0
            private set

        override fun probeDeviceCapabilities(): DeviceCapabilities? = capabilities

        override suspend fun runBenchmark(
            packId: String,
            installedFilePath: String,
            cancellation: TransferCancellationToken,
        ): OfflineBenchmarkMetrics? {
            if (cancellation.isCancelled) return null
            runCount++
            return onRun(packId, installedFilePath)
        }
    }

    @Test
    fun redirect302PreservesRangeHeaderAndResumesWith206AndVerifiesSha256() =
        runTest(StandardTestDispatcher()) {
            val payload = ByteArray(512 * 1024) { idx -> ((idx * 31) and 0xFF).toByte() }
            val desc = testDescriptor(payload = payload)
            val storage = InMemoryModelPackStoragePort()
            val resumeOffset = 128 * 1024
            storage.partFiles[desc.localFileName] = payload.copyOfRange(0, resumeOffset)

            val transfer =
                FakeModelPackTransferPort { req, _, onHeaders, onChunk ->
                    when {
                        req.url.endsWith("/files/${desc.id}.litertlm") -> {
                            val headers =
                                SingleHopHeaders(
                                    statusCode = 302,
                                    location = "../cdn/final.litertlm?sig=abc",
                                )
                            assertFalse(onHeaders(headers))
                            SingleHopOutcome.Completed(headers = headers, bytesStreamed = 0L)
                        }
                        req.url == "https://models.wordway.test/cdn/final.litertlm?sig=abc" -> {
                            assertEquals("bytes=$resumeOffset-", req.rangeHeader)
                            val remainder = payload.copyOfRange(resumeOffset, payload.size)
                            val headers =
                                SingleHopHeaders(
                                    statusCode = 206,
                                    contentRange = "bytes $resumeOffset-${payload.size - 1}/${payload.size}",
                                    contentLength = remainder.size.toLong(),
                                )
                            assertTrue(onHeaders(headers))
                            onChunk(remainder, remainder.size)
                            SingleHopOutcome.Completed(headers = headers, bytesStreamed = remainder.size.toLong())
                        }
                        else -> SingleHopOutcome.TransportError("Unexpected URL: ${req.url}")
                    }
                }

            val driver = createInMemorySqlDriver()
            driver.use {
                val core =
                    WordwayCore(
                        driver = it,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )

                val started = assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                assertEquals(resumeOffset.toLong(), started.resumeOffsetBytes)
                advanceUntilIdle()

                assertEquals(2, transfer.seenRequests.size)
                assertEquals("bytes=$resumeOffset-", transfer.seenRequests[0].rangeHeader)
                assertEquals("bytes=$resumeOffset-", transfer.seenRequests[1].rangeHeader)

                assertTrue(core.modelPacks.isOfflineCoreReady())
                assertTrue(core.ask.state.value.isOfflineCoreReady)
                assertEquals(OfflineSetupBannerState.Hidden, core.modelPacks.state.value.offlineSetupBanner)
                val item =
                    core.modelPacks.state.value.visibleV1Items
                        .single()
                val stage = assertIs<PackStage.Installed>(item.stage)
                assertTrue(stage.isActiveCore)
                assertNotNull(core.modelPacks.activeInstalledCoreFilePath())
                assertTrue(payload.contentEquals(storage.installedFiles[desc.localFileName]))
                assertNull(storage.partFiles[desc.localFileName])
                core.close()
            }
        }

    @Test
    fun rejectsNonHttpRedirectSchemeAndEnforcesEightHopCap() =
        runTest(StandardTestDispatcher()) {
            val payload = ByteArray(1024) { 7 }
            val desc = testDescriptor(payload = payload)

            // 1. Disallowed redirect scheme (file://)
            val storage1 = InMemoryModelPackStoragePort()
            val badSchemeTransfer =
                FakeModelPackTransferPort { _, _, onHeaders, _ ->
                    val headers = SingleHopHeaders(statusCode = 302, location = "file:///etc/passwd")
                    onHeaders(headers)
                    SingleHopOutcome.Completed(headers, 0L)
                }
            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = badSchemeTransfer,
                        modelPackStoragePort = storage1,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()
                assertEquals(1, badSchemeTransfer.seenRequests.size)
                val failedStage =
                    assertIs<PackStage.Failed>(
                        core.modelPacks.state.value.visibleV1Items
                            .single()
                            .stage,
                    )
                assertTrue(failedStage.messageVi.contains("giao thức"))
                core.close()
            }

            // 2. Exceeding 8 redirect hops
            val storage2 = InMemoryModelPackStoragePort()
            var hopCounter = 0
            val loopTransfer =
                FakeModelPackTransferPort { _, _, onHeaders, _ ->
                    val headers = SingleHopHeaders(statusCode = 302, location = "/hop/${++hopCounter}")
                    onHeaders(headers)
                    SingleHopOutcome.Completed(headers, 0L)
                }
            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = loopTransfer,
                        modelPackStoragePort = storage2,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()
                // Initial hop (0) + 8 redirects = 9 single-hop requests max
                assertEquals(9, loopTransfer.seenRequests.size)
                val failedStage =
                    assertIs<PackStage.Failed>(
                        core.modelPacks.state.value.visibleV1Items
                            .single()
                            .stage,
                    )
                assertTrue(failedStage.messageVi.contains("chuyển hướng"))
                core.close()
            }
        }

    @Test
    fun http416TriggersSingleBoundedRetryFromZeroAndFailsOnSecond416() =
        runTest(StandardTestDispatcher()) {
            val payload = ByteArray(128 * 1024) { idx -> (idx % 251).toByte() }
            val desc = testDescriptor(payload = payload)

            // Case A: First 416 deletes stale .part and retries once with Range = null -> 200 succeeds.
            val storageA = InMemoryModelPackStoragePort()
            storageA.partFiles[desc.localFileName] = ByteArray(64 * 1024) { 1 }
            val transferA =
                FakeModelPackTransferPort { req, _, onHeaders, onChunk ->
                    if (req.rangeHeader != null) {
                        val headers = SingleHopHeaders(statusCode = 416)
                        onHeaders(headers)
                        SingleHopOutcome.Completed(headers, 0L)
                    } else {
                        val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                        assertTrue(onHeaders(headers))
                        onChunk(payload, payload.size)
                        SingleHopOutcome.Completed(headers, payload.size.toLong())
                    }
                }
            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transferA,
                        modelPackStoragePort = storageA,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()
                assertEquals(2, transferA.seenRequests.size)
                assertEquals("bytes=${64 * 1024}-", transferA.seenRequests[0].rangeHeader)
                assertNull(transferA.seenRequests[1].rangeHeader)
                assertTrue(core.modelPacks.isOfflineCoreReady())
                core.close()
            }

            // Case B: Persistent 416 stops after 1 retry (total 2 requests) and marks FAILED.
            val storageB = InMemoryModelPackStoragePort()
            storageB.partFiles[desc.localFileName] = ByteArray(32 * 1024) { 2 }
            val transferB =
                FakeModelPackTransferPort { _, _, onHeaders, _ ->
                    val headers = SingleHopHeaders(statusCode = 416)
                    onHeaders(headers)
                    SingleHopOutcome.Completed(headers, 0L)
                }
            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transferB,
                        modelPackStoragePort = storageB,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()
                assertEquals(2, transferB.seenRequests.size)
                assertIs<PackStage.Failed>(
                    core.modelPacks.state.value.visibleV1Items
                        .single()
                        .stage,
                )
                core.close()
            }
        }

    @Test
    fun twoCadencePersistenceEmits350msRamTicksWithZeroSqliteWritesAndCheckpointsAt2Mb() =
        runTest(StandardTestDispatcher()) {
            val totalBytes = 5 * 1024 * 1024 // 5 MB
            val chunkSize = 512 * 1024 // 512 KB
            val payload = ByteArray(totalBytes) { idx -> (idx and 0x7F).toByte() }
            val desc = testDescriptor(payload = payload)
            val storage = InMemoryModelPackStoragePort()
            var monoMs = 1_000L

            val countingDriver = CountingSqlDriver(createInMemorySqlDriver())
            val writesAfterFirst3RamTicks = mutableListOf<Int>()
            val selectsAfterFirst3RamTicks = mutableListOf<Int>()
            val observedSpeeds = mutableListOf<Long>()
            var checkpointWriteCountAt2Mb = -1

            val transfer =
                FakeModelPackTransferPort { _, _, onHeaders, onChunk ->
                    val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                    assertTrue(onHeaders(headers))
                    countingDriver.resetCounts()

                    var offset = 0
                    var chunkIndex = 0
                    while (offset < payload.size) {
                        val len = minOf(chunkSize, payload.size - offset)
                        val slice = payload.copyOfRange(offset, offset + len)
                        monoMs += 400L // Exceeds 350ms RAM emit cadence on every chunk
                        onChunk(slice, len)
                        yield()
                        offset += len
                        chunkIndex++

                        if (chunkIndex <= 3) {
                            // 512 KB, 1.0 MB, 1.5 MB -> strictly below 2 MB SQLite checkpoint threshold!
                            writesAfterFirst3RamTicks.add(countingDriver.writeCount)
                            selectsAfterFirst3RamTicks.add(countingDriver.queryCount)
                        }
                        if (chunkIndex == 4) {
                            // Exactly 2.0 MB -> triggers 1 coarse SQLite checkpoint!
                            checkpointWriteCountAt2Mb = countingDriver.writeCount
                        }
                    }
                    SingleHopOutcome.Completed(headers, payload.size.toLong())
                }

            countingDriver.use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(desc),
                        monotonicTimeMs = { monoMs },
                        modelPackProgressEmitIntervalMs = 350L,
                        modelPackCheckpointIntervalBytes = 2L * 1024L * 1024L,
                        sessionScope = this,
                    )

                val learnerEmissions = mutableListOf<Int>()
                val cardsEmissions = mutableListOf<Long>()
                val momentsEmissions = mutableListOf<Int>()
                val packEmissions = mutableListOf<ModelPacksUiState>()

                val jLearner = launch { core.learner.state.collect { learnerEmissions.add(it.tracks.size) } }
                val jCards = launch { core.cards.state.collect { cardsEmissions.add(it.revision) } }
                val jMoments = launch { core.moments.state.collect { momentsEmissions.add(it.inboxMoments.size) } }
                val jPacks =
                    launch {
                        core.modelPacks.state.collect { st ->
                            packEmissions.add(st)
                            val stage = st.visibleV1Items.firstOrNull()?.stage
                            if (stage is PackStage.Downloading && stage.speedBytesPerSec > 0L) {
                                observedSpeeds.add(stage.speedBytesPerSec)
                            }
                        }
                    }
                advanceUntilIdle()
                val initialLearnerCount = learnerEmissions.size
                val initialCardsCount = cardsEmissions.size
                val initialMomentsCount = momentsEmissions.size

                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()

                // Cadence 1: First 3 ticks (512 KB, 1 MB, 1.5 MB) did ZERO SQLite writes & ZERO SQLite reads!
                assertEquals(listOf(0, 0, 0), writesAfterFirst3RamTicks)
                assertEquals(listOf(0, 0, 0), selectsAfterFirst3RamTicks)
                // Cadence 2: Crossing 2 MB persisted exactly 1 coarse SQLite checkpoint write!
                assertEquals(1, checkpointWriteCountAt2Mb)
                // Live EMA speeds were emitted on ModelPacksUiState!
                assertTrue(observedSpeeds.isNotEmpty(), "Expected live EMA speed ticks on ModelPacksUiState")
                // Unrelated domain slices NEVER woke up during streaming or install!
                assertEquals(initialLearnerCount, learnerEmissions.size)
                assertEquals(initialCardsCount, cardsEmissions.size)
                assertEquals(initialMomentsCount, momentsEmissions.size)
                assertTrue(core.modelPacks.isOfflineCoreReady())

                jLearner.cancel()
                jCards.cancel()
                jMoments.cancel()
                jPacks.cancel()
                core.close()
            }
        }

    @Test
    fun sha256MismatchPurgesPartFileResetsProgressAndSurfacesFailedStage() =
        runTest(StandardTestDispatcher()) {
            val expectedPayload = ByteArray(16 * 1024) { 42 }
            val corruptedPayload = ByteArray(16 * 1024) { 99 }
            val desc = testDescriptor(payload = expectedPayload)
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                FakeModelPackTransferPort { _, _, onHeaders, onChunk ->
                    val headers = SingleHopHeaders(statusCode = 200, contentLength = corruptedPayload.size.toLong())
                    assertTrue(onHeaders(headers))
                    onChunk(corruptedPayload, corruptedPayload.size)
                    SingleHopOutcome.Completed(headers, corruptedPayload.size.toLong())
                }

            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()

                assertFalse(core.modelPacks.isOfflineCoreReady())
                assertNull(storage.partFiles[desc.localFileName])
                assertNull(storage.installedFiles[desc.localFileName])
                val item =
                    core.modelPacks.state.value.visibleV1Items
                        .single()
                val stage = assertIs<PackStage.Failed>(item.stage)
                assertEquals(0L, stage.downloadedBytes)
                assertTrue(stage.messageVi.contains("SHA-256"))
                core.close()
            }
        }

    @Test
    fun wifiAndStorageGuardsEmitNonDestructivePromptsAndResolveCellularRetry() =
        runTest(StandardTestDispatcher()) {
            val payload = ByteArray(64 * 1024) { 11 }
            val desc = testDescriptor(payload = payload)
            val storage = InMemoryModelPackStoragePort(freeBytes = 1024L) // Too small first
            val transfer =
                FakeModelPackTransferPort(wifi = false) { _, _, onHeaders, onChunk ->
                    val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                    assertTrue(onHeaders(headers))
                    onChunk(payload, payload.size)
                    SingleHopOutcome.Completed(headers, payload.size.toLong())
                }

            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )

                // 1. Cellular blocked -> non-destructive WifiRequired prompt (pack stays NOT_DOWNLOADED!)
                val wifiOutcome = assertIs<PackDownloadOutcome.PromptRequired>(core.modelPacks.downloadPack(desc.id))
                assertIs<PackPrompt.WifiRequired>(wifiOutcome.prompt)
                assertEquals(wifiOutcome.prompt, core.modelPacks.state.value.activePrompt)
                assertEquals(
                    ModelPackStatus.NOT_DOWNLOADED,
                    core.modelPacks.state.value.visibleV1Items
                        .single()
                        .status,
                )

                // 2. Learner allows cellular & retries -> hits InsufficientStorage prompt next!
                val storageOutcome =
                    assertIs<PackDownloadOutcome.PromptRequired>(
                        core.modelPacks.resolvePrompt(PackPromptChoice.ALLOW_CELLULAR_AND_RETRY),
                    )
                assertIs<PackPrompt.InsufficientStorage>(storageOutcome.prompt)
                assertTrue(core.modelPacks.state.value.allowCellularDownload)

                // Dismiss storage prompt
                assertNull(core.modelPacks.resolvePrompt(PackPromptChoice.DISMISS))
                assertNull(core.modelPacks.state.value.activePrompt)

                // 3. Free up storage -> download completes over cellular!
                storage.freeBytes = 1024L * 1024L
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()
                assertTrue(core.modelPacks.isOfflineCoreReady())
                core.close()
            }
        }

    @Test
    fun pauseInvokesCancellationHookPersistsPartBytesAndRemoveFallsBackActiveCore() =
        runTest(StandardTestDispatcher()) {
            val payloadE2b = ByteArray(64 * 1024) { 3 }
            val payloadE4b = ByteArray(64 * 1024) { 5 }
            val descE2b = testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_PACK_ID, payload = payloadE2b)
            val descE4b = testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID, payload = payloadE4b)
            val storage = InMemoryModelPackStoragePort()

            val firstChunkWritten = CompletableDeferred<Unit>()
            val releaseSecondHalf = CompletableDeferred<Unit>()
            var abortHookFired = false
            var shouldBlockFirstAttempt = true

            val transfer =
                FakeModelPackTransferPort { req, cancellation, onHeaders, onChunk ->
                    val targetPayload = if (req.url.contains(descE4b.id)) payloadE4b else payloadE2b
                    val start =
                        req.rangeHeader
                            ?.removePrefix("bytes=")
                            ?.removeSuffix("-")
                            ?.toIntOrNull()
                            ?: 0
                    val headers =
                        if (start > 0) {
                            SingleHopHeaders(
                                statusCode = 206,
                                contentRange = "bytes $start-${targetPayload.size - 1}/${targetPayload.size}",
                                contentLength = (targetPayload.size - start).toLong(),
                            )
                        } else {
                            SingleHopHeaders(statusCode = 200, contentLength = targetPayload.size.toLong())
                        }
                    assertTrue(onHeaders(headers))

                    val unregister =
                        cancellation.onCancel {
                            abortHookFired = true
                            releaseSecondHalf.complete(Unit)
                        }
                    try {
                        if (shouldBlockFirstAttempt && start == 0) {
                            shouldBlockFirstAttempt = false
                            val half = targetPayload.copyOfRange(0, targetPayload.size / 2)
                            onChunk(half, half.size)
                            firstChunkWritten.complete(Unit)
                            releaseSecondHalf.await()
                            if (cancellation.isCancelled) {
                                return@FakeModelPackTransferPort SingleHopOutcome.Cancelled
                            }
                        }
                        val rest = targetPayload.copyOfRange(start, targetPayload.size)
                        onChunk(rest, rest.size)
                        SingleHopOutcome.Completed(headers, rest.size.toLong())
                    } finally {
                        unregister()
                    }
                }

            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(descE2b, descE4b),
                        sessionScope = this,
                    )

                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(descE2b.id))
                // Advance until first half is written and awaiting pause
                advanceUntilIdle()
                assertTrue(firstChunkWritten.isCompleted)

                val paused = assertIs<PackPauseOutcome.Paused>(core.modelPacks.pauseDownload(descE2b.id))
                advanceUntilIdle()
                assertTrue(abortHookFired, "TransferCancellationToken off-thread abort hook must fire on pause")
                assertEquals((payloadE2b.size / 2).toLong(), paused.downloadedBytes)
                assertIs<PackStage.Paused>(
                    core.modelPacks.state.value.visibleV1Items
                        .first { it.descriptor.id == descE2b.id }
                        .stage,
                )

                // Resume E2B -> completes with HTTP 206!
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(descE2b.id))
                advanceUntilIdle()
                assertTrue(core.modelPacks.isOfflineCoreReady())

                // Download & activate E4B, then remove E4B -> falls back to installed E2B!
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(descE4b.id))
                advanceUntilIdle()
                assertIs<CorePackActivationOutcome.Activated>(core.modelPacks.activateCorePack(descE4b.id))
                assertEquals(descE4b.id, core.learner.current().activeCorePackId)

                assertIs<PackRemoveOutcome.Removed>(core.modelPacks.removePack(descE4b.id))
                assertNull(storage.installedFiles[descE4b.localFileName])
                assertEquals(descE2b.id, core.learner.current().activeCorePackId)
                core.close()
            }
        }

    @Test
    fun reconcileOnStartupRecoversCrashWindowInstalledFileAndPurgesCorruptArtifact() =
        runTest(StandardTestDispatcher()) {
            val payloadE2b = ByteArray(32 * 1024) { 17 }
            val payloadE4b = ByteArray(32 * 1024) { 23 }
            val descE2b = testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_PACK_ID, payload = payloadE2b)
            val descE4b = testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID, payload = payloadE4b)
            val storage = InMemoryModelPackStoragePort()

            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackStoragePort = storage,
                        modelPackCatalogDescriptors = listOf(descE2b, descE4b),
                        sessionScope = this,
                    )

                // Both packs were DOWNLOADING in SQLite when process crashed:
                // - E2B had ALREADY completed atomicCommitPart on disk with valid bytes (+ stale .part)
                // - E4B has a corrupted installed file on disk
                core.modelPacks.startDownload(descE2b.id, 1024L * 1024L)
                core.modelPacks.startDownload(descE4b.id, 1024L * 1024L)
                storage.installedFiles[descE2b.localFileName] = payloadE2b
                storage.partFiles[descE2b.localFileName] = ByteArray(100)
                storage.installedFiles[descE4b.localFileName] = ByteArray(32 * 1024) { 99 } // corrupt!

                core.modelPacks.reconcileOnStartup()

                // E2B recovered straight to INSTALLED & stale .part deleted!
                assertTrue(core.modelPacks.isOfflineCoreReady())
                assertEquals(
                    ModelPackStatus.INSTALLED,
                    core.modelPacks
                        .packs()
                        .first { it.id == descE2b.id }
                        .status,
                )
                assertNull(storage.partFiles[descE2b.localFileName])

                // E4B corrupted artifact purged and reset cleanly!
                assertNull(storage.installedFiles[descE4b.localFileName])
                assertEquals(
                    ModelPackStatus.PAUSED,
                    core.modelPacks
                        .packs()
                        .first { it.id == descE4b.id }
                        .status,
                )
                assertEquals(
                    0L,
                    core.modelPacks
                        .packs()
                        .first { it.id == descE4b.id }
                        .downloadedBytes,
                )
                core.close()
            }
        }

    @Test
    fun postInstallCalibrationAndExplicitBenchmarkUpdateRecommendedModeWithoutOverridingLearnerChoice() =
        runTest(StandardTestDispatcher()) {
            val payload = ByteArray(16 * 1024) { 8 }
            val desc = testDescriptor(payload = payload)
            val storage = InMemoryModelPackStoragePort()
            val transfer =
                FakeModelPackTransferPort { _, _, onHeaders, onChunk ->
                    val headers = SingleHopHeaders(statusCode = 200, contentLength = payload.size.toLong())
                    assertTrue(onHeaders(headers))
                    onChunk(payload, payload.size)
                    SingleHopOutcome.Completed(headers, payload.size.toLong())
                }
            val slowMetrics =
                OfflineBenchmarkMetrics(
                    packId = desc.id,
                    initTimeMs = 950L,
                    ttftMs = 5_200L, // Exceeds 3500ms -> Tier B recommends CLOUD
                    prefillTokensPerSec = 18.0,
                    decodeTokensPerSec = 4.2,
                    ramUsedMb = 2900,
                    recordedAtUtcMs = baseUtcMs,
                )
            val benchmarkPort = FakeModelPackBenchmarkPort { _, _ -> slowMetrics }

            createInMemorySqlDriver().use { driver ->
                val core =
                    WordwayCore(
                        driver = driver,
                        clock = FakeClock(utcMs = baseUtcMs),
                        modelPackTransferPort = transfer,
                        modelPackStoragePort = storage,
                        modelPackBenchmarkPort = benchmarkPort,
                        modelPackCatalogDescriptors = listOf(desc),
                        sessionScope = this,
                    )

                assertEquals(ProcessingMode.OFFLINE, core.learner.current().processingMode)
                assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(desc.id))
                advanceUntilIdle()

                // Automatic post-install calibration ran once, updated recommendedProcessingMode -> CLOUD,
                // persisted lastBenchmark, and NEVER overrode Learner's chosen ProcessingMode (OFFLINE)!
                assertEquals(1, benchmarkPort.runCount)
                assertEquals(slowMetrics, core.learner.current().lastBenchmark)
                assertEquals(ProcessingMode.CLOUD, core.learner.state.value.recommendedProcessingMode)
                assertEquals(ProcessingMode.OFFLINE, core.learner.current().processingMode)

                // Explicit Settings benchmark updates BenchmarkUiState -> Completed!
                assertIs<BenchmarkTriggerOutcome.Started>(core.modelPacks.runBenchmark(desc.id))
                advanceUntilIdle()
                assertEquals(2, benchmarkPort.runCount)
                val bench = assertIs<BenchmarkUiState.Completed>(core.modelPacks.state.value.benchmark)
                assertFalse(bench.passed)
                assertEquals(slowMetrics, bench.metrics)
                assertTrue(bench.summaryVi.contains("5200 ms"))
                core.close()
            }
        }

    @Test
    fun pauseDownloadReadsPartFileSizeOutsideDbLock() =
        runTest(StandardTestDispatcher()) {
            val installedPayload = ByteArray(4 * 1024) { 1 }
            val downloadingPayload = ByteArray(64 * 1024) { 2 }
            val descInstalled =
                testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_PACK_ID, payload = installedPayload)
            val descDownloading =
                testDescriptor(id = ModelPackCatalog.CORE_OFFLINE_E4B_PACK_ID, payload = downloadingPayload)

            var onPausePartSizeHook: (() -> Unit)? = null
            val storage =
                object : InMemoryModelPackStoragePort() {
                    override fun partFileSize(descriptor: ModelPackDescriptor): Long {
                        if (descriptor.id == descDownloading.id) {
                            onPausePartSizeHook?.invoke()
                        }
                        return super.partFileSize(descriptor)
                    }
                }
            storage.installedFiles[descInstalled.localFileName] = installedPayload
            val partialSize = 12 * 1024
            storage.partFiles[descDownloading.localFileName] = downloadingPayload.copyOfRange(0, partialSize)

            val transferHold = CompletableDeferred<Unit>()
            val transfer =
                FakeModelPackTransferPort { _, _, onHeaders, _ ->
                    onHeaders(SingleHopHeaders(statusCode = 200, contentLength = downloadingPayload.size.toLong()))
                    transferHold.await()
                    SingleHopOutcome.Cancelled
                }

            val executor = Executors.newSingleThreadExecutor()
            try {
                createInMemorySqlDriver().use { driver ->
                    val core =
                        WordwayCore(
                            driver = driver,
                            clock = FakeClock(utcMs = baseUtcMs),
                            modelPackTransferPort = transfer,
                            modelPackStoragePort = storage,
                            modelPackCatalogDescriptors = listOf(descInstalled, descDownloading),
                            sessionScope = this,
                        )
                    core.modelPacks.reconcileOnStartup()
                    assertIs<PackDownloadOutcome.Started>(core.modelPacks.downloadPack(descDownloading.id))

                    // While pauseDownload calls storagePort.partFileSize, another thread acquires dbLock
                    // via activateCorePack. If partFileSize ran inside dbLock, this future would deadlock.
                    var concurrentActivation: CorePackActivationOutcome? = null
                    onPausePartSizeHook = {
                        val future =
                            executor.submit<CorePackActivationOutcome> {
                                core.modelPacks.activateCorePack(descInstalled.id)
                            }
                        concurrentActivation = future.get(2, TimeUnit.SECONDS)
                    }

                    val paused = assertIs<PackPauseOutcome.Paused>(core.modelPacks.pauseDownload(descDownloading.id))
                    assertEquals(partialSize.toLong(), paused.downloadedBytes)
                    assertIs<CorePackActivationOutcome.Activated>(concurrentActivation)
                    transferHold.complete(Unit)
                    advanceUntilIdle()
                    core.close()
                }
            } finally {
                executor.shutdownNow()
            }
        }
}
