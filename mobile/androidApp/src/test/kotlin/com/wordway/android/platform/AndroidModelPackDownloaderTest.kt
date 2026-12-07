package com.wordway.android.platform

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.wordway.android.BuildConfig
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackMutationOutcome
import com.wordway.shared.core.ModelPackRemoveOutcome
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPackTier
import com.wordway.shared.core.TargetLanguage
import com.wordway.shared.core.WordwayCore
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.NetworkPolicy
import com.wordway.shared.db.WordwayDatabase
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private data class DownloadHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
)

private class LoopbackModelPackServer(
    private val handler: (DownloadHttpRequest, OutputStream) -> Unit,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val running = AtomicBoolean(true)
    val recordedRequests = CopyOnWriteArrayList<DownloadHttpRequest>()

    val baseUrl: String
        get() = "http://127.0.0.1:${serverSocket.localPort}"

    private val acceptor =
        thread(isDaemon = true, name = "wordway-pack-http-acceptor") {
            while (running.get()) {
                val client =
                    try {
                        serverSocket.accept()
                    } catch (_: SocketException) {
                        break
                    }
                thread(isDaemon = true, name = "wordway-pack-http-client") {
                    client.use { socket ->
                        runCatching {
                            val input = BufferedInputStream(socket.getInputStream())
                            val requestLine = readLineCrlf(input) ?: return@runCatching
                            val parts = requestLine.split(" ")
                            val method = parts.getOrElse(0) { "GET" }
                            val path = parts.getOrElse(1) { "/" }
                            val headers = mutableMapOf<String, String>()
                            while (true) {
                                val line = readLineCrlf(input) ?: break
                                if (line.isEmpty()) break
                                val colon = line.indexOf(':')
                                if (colon > 0) {
                                    headers[line.substring(0, colon).trim().lowercase()] =
                                        line.substring(colon + 1).trim()
                                }
                            }
                            val req = DownloadHttpRequest(method = method, path = path, headers = headers)
                            recordedRequests.add(req)
                            handler(req, socket.getOutputStream())
                        }
                    }
                }
            }
        }

    private fun readLineCrlf(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (baos.size() == 0) null else baos.toString(StandardCharsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val bytes = baos.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
        }
    }

    override fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
        acceptor.join(1_000)
    }
}

private class InMemoryModelPackStateSink(
    private val descriptors: Map<String, ModelPackDescriptor>,
) : ModelPackTransferStateSink {
    private val packs = mutableMapOf<String, ModelPack>()
    private val errors = mutableMapOf<String, String>()

    @Synchronized
    fun pack(packId: String): ModelPack? = packs[packId]

    @Synchronized
    fun errorReason(packId: String): String? = errors[packId]

    @Synchronized
    override fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy,
    ): ModelPackMutationOutcome {
        val desc = descriptors[packId] ?: return ModelPackMutationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        if (!networkPolicy.isOnWifi && !networkPolicy.allowCellularDownload) {
            return ModelPackMutationOutcome.Failed(CoreError.WifiRequiredForModelPack(packId))
        }
        val existing = packs[packId]
        val resumed = existing?.downloadedBytes?.coerceIn(0L, desc.sizeBytes) ?: 0L
        val remaining = (desc.sizeBytes - resumed).coerceAtLeast(0L)
        if (freeStorageBytes < remaining) {
            return ModelPackMutationOutcome.Failed(
                CoreError.InsufficientStorageForModelPack(packId, remaining, freeStorageBytes),
            )
        }
        errors.remove(packId)
        val updated =
            ModelPack(
                id = desc.id,
                tier = desc.tier,
                targetLanguage = desc.targetLanguage,
                version = desc.version,
                sizeBytes = desc.sizeBytes,
                downloadedBytes = resumed,
                checksumSha256 = desc.checksumSha256,
                status = ModelPackStatus.DOWNLOADING,
                updatedAtUtcMs = 0L,
            )
        packs[packId] = updated
        return ModelPackMutationOutcome.Succeeded(updated)
    }

    @Synchronized
    override fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): ModelPackMutationOutcome {
        val desc = descriptors[packId] ?: return ModelPackMutationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        val updated =
            ModelPack(
                id = desc.id,
                tier = desc.tier,
                targetLanguage = desc.targetLanguage,
                version = desc.version,
                sizeBytes = desc.sizeBytes,
                downloadedBytes = downloadedBytes,
                checksumSha256 = desc.checksumSha256,
                status = ModelPackStatus.DOWNLOADING,
                updatedAtUtcMs = 0L,
            )
        packs[packId] = updated
        return ModelPackMutationOutcome.Succeeded(updated)
    }

    @Synchronized
    override fun pauseModelPackDownload(packId: String): ModelPackMutationOutcome {
        val existing = packs[packId] ?: return ModelPackMutationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        val updated = existing.copy(status = ModelPackStatus.PAUSED)
        packs[packId] = updated
        return ModelPackMutationOutcome.Succeeded(updated)
    }

    @Synchronized
    override fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): ModelPackMutationOutcome {
        val desc = descriptors[packId] ?: return ModelPackMutationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        if (!actualChecksumSha256.equals(desc.checksumSha256, ignoreCase = true)) {
            errors[packId] = "Checksum SHA-256 không khớp"
            packs[packId] =
                ModelPack(
                    id = desc.id,
                    tier = desc.tier,
                    targetLanguage = desc.targetLanguage,
                    version = desc.version,
                    sizeBytes = desc.sizeBytes,
                    downloadedBytes = 0L,
                    checksumSha256 = desc.checksumSha256,
                    status = ModelPackStatus.FAILED,
                    updatedAtUtcMs = 0L,
                )
            return ModelPackMutationOutcome.Failed(CoreError.ModelPackChecksumMismatch(packId))
        }
        errors.remove(packId)
        val updated =
            ModelPack(
                id = desc.id,
                tier = desc.tier,
                targetLanguage = desc.targetLanguage,
                version = desc.version,
                sizeBytes = desc.sizeBytes,
                downloadedBytes = desc.sizeBytes,
                checksumSha256 = desc.checksumSha256,
                status = ModelPackStatus.INSTALLED,
                updatedAtUtcMs = 0L,
            )
        packs[packId] = updated
        return ModelPackMutationOutcome.Succeeded(updated)
    }

    @Synchronized
    override fun failModelPackDownload(
        packId: String,
        reason: String,
    ): ModelPackMutationOutcome {
        val desc = descriptors[packId] ?: return ModelPackMutationOutcome.Failed(CoreError.ModelPackNotFound(packId))
        val existing = packs[packId]
        if (reason.isNotBlank()) {
            errors[packId] = reason
        }
        val updated =
            ModelPack(
                id = desc.id,
                tier = desc.tier,
                targetLanguage = desc.targetLanguage,
                version = desc.version,
                sizeBytes = desc.sizeBytes,
                downloadedBytes = existing?.downloadedBytes ?: 0L,
                checksumSha256 = desc.checksumSha256,
                status = ModelPackStatus.FAILED,
                updatedAtUtcMs = 0L,
            )
        packs[packId] = updated
        return ModelPackMutationOutcome.Succeeded(updated)
    }

    @Synchronized
    override fun removeModelPack(packId: String): ModelPackRemoveOutcome {
        packs.remove(packId)
        errors.remove(packId)
        return ModelPackRemoveOutcome.Removed(packId)
    }
}

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }

private fun createInMemoryCore(): Pair<JdbcSqliteDriver, WordwayCore> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    WordwayDatabase.Schema.create(driver)
    val core = WordwayCore(driver = driver)
    return driver to core
}

class AndroidModelPackDownloaderTest {
    @Test
    fun `full download follows HTTP 302 redirect, verifies SHA-256, and atomically installs litertlm`() =
        runBlocking {
            val payload = ByteArray(192 * 1024) { idx -> ((idx * 31 + 17) and 0xFF).toByte() }
            val expectedSha = sha256Hex(payload)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-redirect").toFile()
            try {
                LoopbackModelPackServer { req, out ->
                    when (req.path) {
                        "/resolve/main/test-pack.litertlm" -> {
                            val response =
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: /cdn/blobs/test-pack.litertlm\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(response.toByteArray(StandardCharsets.UTF_8))
                            out.flush()
                        }
                        "/cdn/blobs/test-pack.litertlm" -> {
                            val head =
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/octet-stream\r\n" +
                                    "Content-Length: ${payload.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                            out.write(payload)
                            out.flush()
                        }
                        else -> {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                            out.flush()
                        }
                    }
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "test-pack-v1",
                            tier = ModelPackTier.CORE_OFFLINE,
                            targetLanguage = null,
                            displayName = "Test Pack",
                            version = "1.0.0",
                            sizeBytes = payload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "test-pack.litertlm",
                            localFileName = "test-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/resolve/main/test-pack.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader =
                        AndroidModelPackDownloader(
                            storageDir = tempDir,
                            connectivityChecker = ConnectivityChecker { true },
                            progressEmitIntervalMs = 20L,
                        )

                    val job =
                        downloader.startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        )
                    job.join()

                    val installedFile = downloader.installedModelFile(descriptor)
                    assertNotNull(installedFile, "Installed .litertlm file should exist after SHA-256 match")
                    assertTrue(installedFile.isFile)
                    assertContentEquals(payload, installedFile.readBytes())
                    assertFalse(
                        File(tempDir, "${descriptor.localFileName}.part").exists(),
                        "Temporary .part file must be atomically renamed away",
                    )
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(descriptor.id)?.status)
                    assertEquals(payload.size.toLong(), sink.pack(descriptor.id)?.downloadedBytes)
                    assertEquals(
                        listOf("/resolve/main/test-pack.litertlm", "/cdn/blobs/test-pack.litertlm"),
                        server.recordedRequests.map { it.path },
                    )
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `mid-stream pause preserves part file and resumes via HTTP 206 Partial Content matching SHA-256`() =
        runBlocking {
            val payload = ByteArray(256 * 1024) { idx -> ((idx * 73 + 9) and 0xFF).toByte() }
            val expectedSha = sha256Hex(payload)
            val firstSliceSize = 96 * 1024
            val firstSliceWritten = CountDownLatch(1)
            val releasePausedConnection = CountDownLatch(1)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-resume").toFile()

            try {
                LoopbackModelPackServer { req, out ->
                    when (req.path) {
                        "/resolve/main/resumable.litertlm" -> {
                            val redirect =
                                "HTTP/1.1 302 Found\r\n" +
                                    "Location: /cdn/resumable.litertlm\r\n" +
                                    "Content-Length: 0\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(redirect.toByteArray(StandardCharsets.UTF_8))
                            out.flush()
                        }
                        "/cdn/resumable.litertlm" -> {
                            val rangeHeader = req.headers["range"]
                            if (rangeHeader == null) {
                                val head =
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/octet-stream\r\n" +
                                        "Accept-Ranges: bytes\r\n" +
                                        "Content-Length: ${payload.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                out.write(head.toByteArray(StandardCharsets.UTF_8))
                                out.write(payload, 0, firstSliceSize)
                                out.flush()
                                firstSliceWritten.countDown()
                                // Hold connection open until caller pauses so transfer pauses deterministically mid-stream.
                                releasePausedConnection.await(5, TimeUnit.SECONDS)
                            } else {
                                val startOffset =
                                    rangeHeader
                                        .removePrefix("bytes=")
                                        .substringBefore("-")
                                        .toInt()
                                val remaining = payload.size - startOffset
                                val head =
                                    "HTTP/1.1 206 Partial Content\r\n" +
                                        "Content-Type: application/octet-stream\r\n" +
                                        "Content-Range: bytes $startOffset-${payload.size - 1}/${payload.size}\r\n" +
                                        "Content-Length: $remaining\r\n" +
                                        "Connection: close\r\n\r\n"
                                out.write(head.toByteArray(StandardCharsets.UTF_8))
                                out.write(payload, startOffset, remaining)
                                out.flush()
                            }
                        }
                    }
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "resumable-pack-v1",
                            tier = ModelPackTier.TARGET_LANGUAGE,
                            targetLanguage = TargetLanguage.EN,
                            displayName = "Resumable Pack",
                            version = "1.0.0",
                            sizeBytes = payload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "resumable.litertlm",
                            localFileName = "resumable-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/resolve/main/resumable.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader =
                        AndroidModelPackDownloader(
                            storageDir = tempDir,
                            connectivityChecker = ConnectivityChecker { true },
                            progressEmitIntervalMs = 20L,
                        )

                    val partFile = downloader.partFile(descriptor)
                    val firstJob =
                        downloader.startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        )

                    assertTrue(firstSliceWritten.await(5, TimeUnit.SECONDS), "Server should send first slice")
                    val deadlineMs = System.currentTimeMillis() + 5_000L
                    while (partFile.length() < firstSliceSize.toLong() && System.currentTimeMillis() < deadlineMs) {
                        Thread.sleep(15)
                    }
                    assertEquals(firstSliceSize.toLong(), partFile.length())

                    downloader.pause(descriptor.id, sink)
                    releasePausedConnection.countDown()
                    firstJob.join()

                    assertTrue(partFile.isFile, ".part file must remain preserved on disk after pause")
                    val pausedBytes = partFile.length()
                    assertEquals(firstSliceSize.toLong(), pausedBytes)
                    assertEquals(ModelPackStatus.PAUSED, sink.pack(descriptor.id)?.status)
                    assertEquals(pausedBytes, sink.pack(descriptor.id)?.downloadedBytes)
                    assertNull(downloader.installedModelFile(descriptor))

                    val resumeJob =
                        downloader.startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        )
                    resumeJob.join()

                    val installedFile = downloader.installedModelFile(descriptor)
                    assertNotNull(installedFile, "Resumed download should verify and install final .litertlm")
                    assertFalse(partFile.exists())
                    val finalBytes = installedFile.readBytes()
                    assertContentEquals(payload, finalBytes)
                    assertEquals(expectedSha, sha256Hex(finalBytes))
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(descriptor.id)?.status)

                    val cdnRequests = server.recordedRequests.filter { it.path == "/cdn/resumable.litertlm" }
                    assertEquals(2, cdnRequests.size)
                    assertNull(cdnRequests[0].headers["range"])
                    assertEquals("bytes=$pausedBytes-", cdnRequests[1].headers["range"])
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `corrupted payload fails SHA-256 verification, deletes part file, and surfaces Vietnamese error`() =
        runBlocking {
            val expectedPayload = ByteArray(128 * 1024) { idx -> (idx and 0xFF).toByte() }
            val corruptedPayload = expectedPayload.copyOf().also { it[100] = (it[100].toInt() xor 0xFF).toByte() }
            val expectedSha = sha256Hex(expectedPayload)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-corrupt").toFile()

            try {
                LoopbackModelPackServer { _, out ->
                    val head =
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/octet-stream\r\n" +
                            "Content-Length: ${corruptedPayload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    out.write(corruptedPayload)
                    out.flush()
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "corrupt-pack-v1",
                            tier = ModelPackTier.CORE_OFFLINE,
                            targetLanguage = null,
                            displayName = "Corrupt Pack",
                            version = "1.0.0",
                            sizeBytes = expectedPayload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "corrupt.litertlm",
                            localFileName = "corrupt-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/corrupt.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader =
                        AndroidModelPackDownloader(
                            storageDir = tempDir,
                            connectivityChecker = ConnectivityChecker { true },
                        )

                    downloader
                        .startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()

                    assertFalse(
                        downloader.partFile(descriptor).exists(),
                        "Corrupted .part file must be deleted on SHA-256 mismatch",
                    )
                    assertNull(downloader.installedModelFile(descriptor))
                    assertEquals(ModelPackStatus.FAILED, sink.pack(descriptor.id)?.status)
                    val errorReason = sink.errorReason(descriptor.id)
                    assertNotNull(errorReason)
                    assertTrue(errorReason.contains("SHA-256"), "Error should mention SHA-256: $errorReason")
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `removePack deletes litertlm and part files from disk and resets ModelPacksModule state to NOT_DOWNLOADED`() {
        val tempDir = Files.createTempDirectory("wordway-pack-dl-remove").toFile()
        val (driver, core) = createInMemoryCore()
        try {
            val descriptor =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
            val downloader = AndroidModelPackDownloader(storageDir = tempDir)

            val startRes =
                core.modelPacks.startDownload(
                    packId = descriptor.id,
                    freeStorageBytes = 10L * 1024L * 1024L * 1024L,
                    networkPolicy = NetworkPolicy(isOnWifi = true),
                )
            assertTrue(startRes is ModelPackMutationOutcome.Succeeded)
            val completeRes = core.modelPacks.completeDownload(descriptor.id, descriptor.checksumSha256)
            assertTrue(completeRes is ModelPackMutationOutcome.Succeeded)

            val installedFile = File(tempDir, descriptor.localFileName).apply { writeBytes(ByteArray(2048) { 7 }) }
            val strayPartFile = downloader.partFile(descriptor).apply { writeBytes(ByteArray(512) { 3 }) }
            assertNotNull(downloader.installedModelFile(descriptor))
            assertTrue(strayPartFile.exists())

            downloader.removePack(descriptor, core.modelPacks)

            assertFalse(installedFile.exists(), "Installed .litertlm file must be deleted")
            assertFalse(strayPartFile.exists(), "Temporary .part file must be deleted")
            assertNull(downloader.installedModelFile(descriptor))
            val entry = core.modelPacks.catalog().first { it.descriptor.id == descriptor.id }
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, entry.status)
            assertEquals(0L, entry.downloadedBytes)
        } finally {
            core.close()
            driver.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `scanDiskState and startup reconciliation pause interrupted downloads and reset externally deleted packs`() {
        val tempDir = Files.createTempDirectory("wordway-pack-dl-reconcile").toFile()
        val (driver, core) = createInMemoryCore()
        try {
            val coreDesc = requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.CORE_OFFLINE_PACK_ID))
            val frDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.FR)))
            val enDesc =
                requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.targetLanguagePackId(TargetLanguage.EN)))
            val downloader = AndroidModelPackDownloader(storageDir = tempDir)

            // 1. Interrupted DOWNLOADING pack with a real 123,456-byte .part file on disk
            core.modelPacks.startDownload(
                packId = coreDesc.id,
                freeStorageBytes = 10L * 1024L * 1024L * 1024L,
                networkPolicy = NetworkPolicy(isOnWifi = true),
            )
            val expectedPartialBytes = 123_456L
            downloader.partFile(coreDesc).writeBytes(ByteArray(expectedPartialBytes.toInt()) { 1 })

            // 2. INSTALLED pack whose .litertlm file was externally deleted
            core.modelPacks.startDownload(
                packId = frDesc.id,
                freeStorageBytes = 10L * 1024L * 1024L * 1024L,
                networkPolicy = NetworkPolicy(isOnWifi = true),
            )
            core.modelPacks.completeDownload(frDesc.id, frDesc.checksumSha256)

            // 3. INSTALLED pack whose .litertlm file IS present on disk
            core.modelPacks.startDownload(
                packId = enDesc.id,
                freeStorageBytes = 10L * 1024L * 1024L * 1024L,
                networkPolicy = NetworkPolicy(isOnWifi = true),
            )
            core.modelPacks.completeDownload(enDesc.id, enDesc.checksumSha256)
            File(tempDir, enDesc.localFileName).writeBytes(ByteArray(4096) { 9 })

            val (installedIds, partialBytesByPackId) = downloader.scanDiskState(ModelPackCatalog.entries)
            assertEquals(setOf(enDesc.id), installedIds)
            assertEquals(mapOf(coreDesc.id to expectedPartialBytes), partialBytesByPackId)

            core.modelPacks.reconcileStorage(
                installedPackIdsOnDisk = installedIds,
                partialBytesByPackId = partialBytesByPackId,
            )

            val catalogById = core.modelPacks.catalog().associateBy { it.descriptor.id }
            val coreEntry = requireNotNull(catalogById[coreDesc.id])
            assertEquals(ModelPackStatus.PAUSED, coreEntry.status)
            assertEquals(expectedPartialBytes, coreEntry.downloadedBytes)

            val frEntry = requireNotNull(catalogById[frDesc.id])
            assertEquals(ModelPackStatus.NOT_DOWNLOADED, frEntry.status)
            assertEquals(0L, frEntry.downloadedBytes)

            val enEntry = requireNotNull(catalogById[enDesc.id])
            assertEquals(ModelPackStatus.INSTALLED, enEntry.status)
        } finally {
            core.close()
            driver.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `missing mirror URL surfaces Vietnamese notice and Wi-Fi guard respects allowCellularDownload toggle`() =
        runBlocking {
            val tempDir = Files.createTempDirectory("wordway-pack-dl-guards").toFile()
            val (driver, core) = createInMemoryCore()
            try {
                // Verify BuildConfig field exists and defaults cleanly to empty string
                assertNotNull(BuildConfig.WORDWAY_MODEL_PACK_BASE_URL)

                val pamDesc =
                    requireNotNull(ModelPackCatalog.descriptorFor(ModelPackCatalog.PRONUNCIATION_PAM_EN_PACK_ID))
                val downloaderOfflineWifi =
                    AndroidModelPackDownloader(
                        storageDir = tempDir,
                        mirrorBaseUrl = "",
                        connectivityChecker = ConnectivityChecker { false },
                    )

                // PAM pack with no custom mirror configured fails cleanly with Vietnamese notice
                downloaderOfflineWifi
                    .startOrResume(
                        descriptor = pamDesc,
                        modelPacks = core.modelPacks,
                        freeStorageBytes = 10L * 1024L * 1024L * 1024L,
                        allowCellularDownload = true,
                    ).join()
                val pamEntry = core.modelPacks.catalog().first { it.descriptor.id == pamDesc.id }
                assertEquals(ModelPackStatus.FAILED, pamEntry.status)
                assertEquals(ModelPackCatalog.PAM_CUSTOM_MIRROR_NOTICE_VI, pamEntry.lastErrorReason)

                // Cellular blocked when allowCellularDownload = false, permitted when enabled
                val payload = ByteArray(64 * 1024) { idx -> (idx * 13 and 0xFF).toByte() }
                val expectedSha = sha256Hex(payload)
                val hits = AtomicInteger(0)
                LoopbackModelPackServer { _, out ->
                    hits.incrementAndGet()
                    val head =
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/octet-stream\r\n" +
                            "Content-Length: ${payload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    out.write(payload)
                    out.flush()
                }.use { server ->
                    val customDesc =
                        ModelPackDescriptor(
                            id = "cell-pack-v1",
                            tier = ModelPackTier.TARGET_LANGUAGE,
                            targetLanguage = TargetLanguage.JA,
                            displayName = "Cellular Guard Pack",
                            version = "1.0.0",
                            sizeBytes = payload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "cell.litertlm",
                            localFileName = "cell-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/cell.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(customDesc.id to customDesc))
                    // First attempt on cellular with opt-in disabled -> blocked before HTTP call
                    downloaderOfflineWifi
                        .startOrResume(
                            descriptor = customDesc,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()
                    assertEquals(0, hits.get(), "No HTTP request may fire when Wi-Fi guard blocks cellular download")
                    assertTrue(
                        downloaderOfflineWifi.transferMetrics.value[customDesc.id]
                            ?.errorMessage
                            ?.contains("Wi-Fi") == true,
                    )

                    // Second attempt with allowCellularDownload = true -> succeeds
                    downloaderOfflineWifi
                        .startOrResume(
                            descriptor = customDesc,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = true,
                        ).join()
                    assertEquals(1, hits.get())
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(customDesc.id)?.status)
                }
            } finally {
                core.close()
                driver.close()
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `unexpected mid-stream disconnect preserves part file for resume and 200 OK fallback truncates cleanly`() =
        runBlocking {
            val payload = ByteArray(192 * 1024) { idx -> ((idx * 19 + 5) and 0xFF).toByte() }
            val expectedSha = sha256Hex(payload)
            val attempt = AtomicInteger(0)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-eof-fallback").toFile()

            try {
                LoopbackModelPackServer { req, out ->
                    when (attempt.incrementAndGet()) {
                        1 -> {
                            // Truncated stream: advertise full Content-Length but close after 64 KB
                            val head =
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/octet-stream\r\n" +
                                    "Content-Length: ${payload.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                            out.write(payload, 0, 64 * 1024)
                            out.flush()
                        }
                        else -> {
                            // Server ignores Range header and returns full 200 OK from byte 0
                            assertEquals("bytes=${64 * 1024}-", req.headers["range"])
                            val head =
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: application/octet-stream\r\n" +
                                    "Content-Length: ${payload.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                            out.write(head.toByteArray(StandardCharsets.UTF_8))
                            out.write(payload)
                            out.flush()
                        }
                    }
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "trunc-pack-v1",
                            tier = ModelPackTier.CORE_OFFLINE,
                            targetLanguage = null,
                            displayName = "Truncated Pack",
                            version = "1.0.0",
                            sizeBytes = payload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "trunc.litertlm",
                            localFileName = "trunc-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/trunc.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader = AndroidModelPackDownloader(storageDir = tempDir)

                    // First attempt gets truncated at 64 KB -> must preserve .part (NOT delete as SHA-256 corrupt!)
                    downloader
                        .startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()

                    val partFile = downloader.partFile(descriptor)
                    assertTrue(partFile.isFile, ".part must remain intact after premature connection drop")
                    assertEquals(64L * 1024L, partFile.length())
                    assertEquals(ModelPackStatus.FAILED, sink.pack(descriptor.id)?.status)
                    assertTrue(sink.errorReason(descriptor.id)?.contains("Mất kết nối") == true)

                    // Second attempt receives 200 OK instead of 206 -> truncates .part and installs cleanly
                    downloader
                        .startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()

                    val installed = downloader.installedModelFile(descriptor)
                    assertNotNull(installed)
                    assertContentEquals(payload, installed.readBytes())
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(descriptor.id)?.status)
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `rejects non-HTTP redirect scheme such as file URI cleanly without installing`() =
        runBlocking {
            val tempDir = Files.createTempDirectory("wordway-pack-dl-bad-redirect").toFile()
            val secretFile = File(tempDir, "secret.txt").apply { writeText("do-not-read-me") }
            try {
                LoopbackModelPackServer { _, out ->
                    val response =
                        "HTTP/1.1 302 Found\r\n" +
                            "Location: ${secretFile.toURI()}\r\n" +
                            "Content-Length: 0\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(response.toByteArray(StandardCharsets.UTF_8))
                    out.flush()
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "bad-redirect-pack-v1",
                            tier = ModelPackTier.CORE_OFFLINE,
                            targetLanguage = null,
                            displayName = "Bad Redirect Pack",
                            version = "1.0.0",
                            sizeBytes = 64L,
                            checksumSha256 = sha256Hex("do-not-read-me".toByteArray()),
                            fileName = "bad.litertlm",
                            localFileName = "bad-redirect-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/bad.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader = AndroidModelPackDownloader(storageDir = tempDir)

                    downloader
                        .startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()

                    assertNull(downloader.installedModelFile(descriptor))
                    assertFalse(downloader.partFile(descriptor).exists())
                    assertEquals(ModelPackStatus.FAILED, sink.pack(descriptor.id)?.status)
                    val reason = sink.errorReason(descriptor.id)
                    assertNotNull(reason)
                    assertTrue(
                        reason.contains("file", ignoreCase = true) || reason.contains("giao thức", ignoreCase = true),
                        "Failure reason should identify rejected redirect scheme: $reason",
                    )
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `rapid pause and immediate resume joins prior job cleanly with no part-file corruption or ghost metrics`() =
        runBlocking {
            val payload = ByteArray(256 * 1024) { idx -> ((idx * 41 + 13) and 0xFF).toByte() }
            val expectedSha = sha256Hex(payload)
            val firstSliceSent = CountDownLatch(1)
            val releaseFirstSocket = CountDownLatch(1)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-rapid-resume").toFile()

            try {
                LoopbackModelPackServer { req, out ->
                    val rangeHeader = req.headers["range"]
                    if (rangeHeader == null) {
                        val head =
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Accept-Ranges: bytes\r\n" +
                                "Content-Length: ${payload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                        out.write(head.toByteArray(StandardCharsets.UTF_8))
                        out.write(payload, 0, 64 * 1024)
                        out.flush()
                        firstSliceSent.countDown()
                        releaseFirstSocket.await(5, TimeUnit.SECONDS)
                    } else {
                        val startOffset =
                            rangeHeader
                                .removePrefix("bytes=")
                                .substringBefore("-")
                                .toInt()
                        val remaining = payload.size - startOffset
                        val head =
                            "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Range: bytes $startOffset-${payload.size - 1}/${payload.size}\r\n" +
                                "Content-Length: $remaining\r\n" +
                                "Connection: close\r\n\r\n"
                        out.write(head.toByteArray(StandardCharsets.UTF_8))
                        out.write(payload, startOffset, remaining)
                        out.flush()
                    }
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "rapid-resume-pack-v1",
                            tier = ModelPackTier.CORE_OFFLINE,
                            targetLanguage = null,
                            displayName = "Rapid Resume Pack",
                            version = "1.0.0",
                            sizeBytes = payload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "rapid.litertlm",
                            localFileName = "rapid-resume-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/rapid.litertlm",
                        )
                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader =
                        AndroidModelPackDownloader(
                            storageDir = tempDir,
                            progressEmitIntervalMs = 15L,
                        )

                    val firstJob =
                        downloader.startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        )
                    assertTrue(firstSliceSent.await(5, TimeUnit.SECONDS))
                    val partFile = downloader.partFile(descriptor)
                    val deadline = System.currentTimeMillis() + 5_000L
                    while (partFile.length() < 64L * 1024L && System.currentTimeMillis() < deadline) {
                        Thread.sleep(10)
                    }

                    // Immediately pause AND resume without waiting for firstJob to finish!
                    downloader.pause(descriptor.id, sink)
                    val resumedJob =
                        downloader.startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        )
                    releaseFirstSocket.countDown()

                    firstJob.join()
                    resumedJob.join()

                    val installed = downloader.installedModelFile(descriptor)
                    assertNotNull(installed, "Rapid pause+resume must still verify and install cleanly")
                    assertContentEquals(payload, installed.readBytes())
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(descriptor.id)?.status)
                    assertNull(
                        downloader.transferMetrics.value[descriptor.id],
                        "No stale metrics should remain after resumed install completes",
                    )
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `atomic replace overwrites pre-existing target file without corrupting or leaving part file`() =
        runBlocking {
            val newPayload = ByteArray(96 * 1024) { idx -> ((idx * 53 + 3) and 0xFF).toByte() }
            val expectedSha = sha256Hex(newPayload)
            val tempDir = Files.createTempDirectory("wordway-pack-dl-atomic-replace").toFile()

            try {
                LoopbackModelPackServer { _, out ->
                    val head =
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/octet-stream\r\n" +
                            "Content-Length: ${newPayload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    out.write(newPayload)
                    out.flush()
                }.use { server ->
                    val descriptor =
                        ModelPackDescriptor(
                            id = "replace-pack-v1",
                            tier = ModelPackTier.TARGET_LANGUAGE,
                            targetLanguage = TargetLanguage.JA,
                            displayName = "Replace Pack",
                            version = "1.0.0",
                            sizeBytes = newPayload.size.toLong(),
                            checksumSha256 = expectedSha,
                            fileName = "replace.litertlm",
                            localFileName = "replace-pack-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/replace.litertlm",
                        )
                    // Pre-populate an existing stale target file on disk (e.g. previous version/corrupt artifact).
                    val existingTarget =
                        File(tempDir, descriptor.localFileName).apply {
                            writeBytes("old-stale-weights".toByteArray())
                        }
                    assertTrue(existingTarget.isFile)

                    val sink = InMemoryModelPackStateSink(mapOf(descriptor.id to descriptor))
                    val downloader = AndroidModelPackDownloader(storageDir = tempDir)

                    downloader
                        .startOrResume(
                            descriptor = descriptor,
                            stateSink = sink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                            allowCellularDownload = false,
                        ).join()

                    val installed = downloader.installedModelFile(descriptor)
                    assertNotNull(installed)
                    assertContentEquals(newPayload, installed.readBytes())
                    assertFalse(downloader.partFile(descriptor).exists())
                    assertEquals(ModelPackStatus.INSTALLED, sink.pack(descriptor.id)?.status)
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }

    @Test
    fun `concurrent multi-pack downloads serialize all stateSink calls without overlap`() =
        runBlocking {
            val payloadA = ByteArray(192 * 1024) { idx -> ((idx * 11 + 1) and 0xFF).toByte() }
            val payloadB = ByteArray(192 * 1024) { idx -> ((idx * 29 + 7) and 0xFF).toByte() }
            val tempDir = Files.createTempDirectory("wordway-pack-dl-serial-sink").toFile()

            try {
                LoopbackModelPackServer { req, out ->
                    val body = if (req.path == "/a.litertlm") payloadA else payloadB
                    val head =
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/octet-stream\r\n" +
                            "Content-Length: ${body.size}\r\n" +
                            "Connection: close\r\n\r\n"
                    out.write(head.toByteArray(StandardCharsets.UTF_8))
                    // Stream in 16 KB chunks to generate multiple concurrent progress callbacks.
                    var off = 0
                    while (off < body.size) {
                        val len = minOf(16 * 1024, body.size - off)
                        out.write(body, off, len)
                        out.flush()
                        off += len
                        Thread.sleep(5)
                    }
                }.use { server ->
                    val descA =
                        ModelPackDescriptor(
                            id = "serial-a-v1",
                            tier = ModelPackTier.TARGET_LANGUAGE,
                            targetLanguage = TargetLanguage.EN,
                            displayName = "Pack A",
                            version = "1.0.0",
                            sizeBytes = payloadA.size.toLong(),
                            checksumSha256 = sha256Hex(payloadA),
                            fileName = "a.litertlm",
                            localFileName = "serial-a-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/a.litertlm",
                        )
                    val descB =
                        ModelPackDescriptor(
                            id = "serial-b-v1",
                            tier = ModelPackTier.TARGET_LANGUAGE,
                            targetLanguage = TargetLanguage.FR,
                            displayName = "Pack B",
                            version = "1.0.0",
                            sizeBytes = payloadB.size.toLong(),
                            checksumSha256 = sha256Hex(payloadB),
                            fileName = "b.litertlm",
                            localFileName = "serial-b-v1.litertlm",
                            downloadUrl = "${server.baseUrl}/b.litertlm",
                        )
                    val backingSink = InMemoryModelPackStateSink(mapOf(descA.id to descA, descB.id to descB))
                    val concurrentEntries = AtomicInteger(0)
                    val maxObservedConcurrency = AtomicInteger(0)

                    fun <T> guarded(block: () -> T): T {
                        val active = concurrentEntries.incrementAndGet()
                        maxObservedConcurrency.accumulateAndGet(active, ::maxOf)
                        try {
                            Thread.sleep(2)
                            return block()
                        } finally {
                            concurrentEntries.decrementAndGet()
                        }
                    }

                    val overlapDetectingSink =
                        object : ModelPackTransferStateSink {
                            override fun startModelPackDownload(
                                packId: String,
                                freeStorageBytes: Long,
                                networkPolicy: NetworkPolicy,
                            ): ModelPackMutationOutcome =
                                guarded { backingSink.startModelPackDownload(packId, freeStorageBytes, networkPolicy) }

                            override fun updateModelPackProgress(
                                packId: String,
                                downloadedBytes: Long,
                            ): ModelPackMutationOutcome =
                                guarded { backingSink.updateModelPackProgress(packId, downloadedBytes) }

                            override fun pauseModelPackDownload(packId: String): ModelPackMutationOutcome =
                                guarded { backingSink.pauseModelPackDownload(packId) }

                            override fun completeModelPackDownload(
                                packId: String,
                                actualChecksumSha256: String,
                            ): ModelPackMutationOutcome =
                                guarded { backingSink.completeModelPackDownload(packId, actualChecksumSha256) }

                            override fun failModelPackDownload(
                                packId: String,
                                reason: String,
                            ): ModelPackMutationOutcome = guarded { backingSink.failModelPackDownload(packId, reason) }

                            override fun removeModelPack(packId: String): ModelPackRemoveOutcome =
                                guarded { backingSink.removeModelPack(packId) }
                        }

                    val downloader =
                        AndroidModelPackDownloader(
                            storageDir = tempDir,
                            progressEmitIntervalMs = 5L,
                        )
                    val jobA =
                        downloader.startOrResume(
                            descriptor = descA,
                            stateSink = overlapDetectingSink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                        )
                    val jobB =
                        downloader.startOrResume(
                            descriptor = descB,
                            stateSink = overlapDetectingSink,
                            freeStorageBytes = 10L * 1024L * 1024L,
                        )
                    jobA.join()
                    jobB.join()

                    assertEquals(
                        1,
                        maxObservedConcurrency.get(),
                        "All stateSink mutations across concurrent pack downloads must be serialized",
                    )
                    assertEquals(ModelPackStatus.INSTALLED, backingSink.pack(descA.id)?.status)
                    assertEquals(ModelPackStatus.INSTALLED, backingSink.pack(descB.id)?.status)
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }
}
