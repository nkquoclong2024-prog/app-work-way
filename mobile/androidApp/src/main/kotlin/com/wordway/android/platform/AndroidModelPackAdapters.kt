package com.wordway.android.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import com.wordway.shared.core.packs.DeviceCapabilities
import com.wordway.shared.core.packs.ModelPackArchiveFormat
import com.wordway.shared.core.packs.ModelPackBenchmarkPort
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDiskScan
import com.wordway.shared.core.packs.ModelPackStoragePort
import com.wordway.shared.core.packs.ModelPackTransferPort
import com.wordway.shared.core.packs.OfflineBenchmarkMetrics
import com.wordway.shared.core.packs.PartFileWriter
import com.wordway.shared.core.packs.SingleHopHeaders
import com.wordway.shared.core.packs.SingleHopOutcome
import com.wordway.shared.core.packs.SingleHopRequest
import com.wordway.shared.core.packs.TransferCancellationToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

private const val STREAM_BUFFER_BYTES = 64 * 1024
private const val READ_POLL_INTERVAL_MS = 250
private const val MODEL_PACKS_STORAGE_SUBDIR = "model_packs"
private const val MAX_ZIP_ARCHIVE_ENTRIES = 512
private const val MIN_ZIP_UNCOMPRESSED_LIMIT_BYTES = 64L * 1024L * 1024L

/**
 * Checks whether the device currently has an unmetered Wi-Fi (or bridged Ethernet) connection.
 */
fun interface ConnectivityChecker {
    fun isOnWifi(): Boolean
}

/**
 * Real Android connectivity probe using [ConnectivityManager] (`TRANSPORT_WIFI` + `TRANSPORT_ETHERNET`
 * fallback so Android Emulator and MuMuPlayer bridged networks are accurately treated as Wi-Fi).
 */
class AndroidConnectivityChecker(
    private val context: Context,
) : ConnectivityChecker {
    override fun isOnWifi(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val capabilities = manager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}

/**
 * Thin Android OS HTTP single-hop adapter behind [ModelPackTransferPort] (ADR-0008).
 *
 * Disables automatic redirect following (`instanceFollowRedirects = false`) and performs zero
 * protocol policy, EMA calculation, or SQLite calls — KMP `ModelPacksModule` owns all redirect,
 * Range/206/416, retry, and telemetry semantics.
 */
class AndroidModelPackTransferAdapter(
    private val connectivityChecker: ConnectivityChecker = ConnectivityChecker { true },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ModelPackTransferPort,
    AutoCloseable {
    constructor(context: Context) : this(
        connectivityChecker = AndroidConnectivityChecker(context.applicationContext),
    )

    private val disconnectScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    override fun close() {
        disconnectScope.cancel()
    }

    override fun isOnWifi(): Boolean = connectivityChecker.isOnWifi()

    override suspend fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome =
        withContext(ioDispatcher) {
            if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                return@withContext SingleHopOutcome.Cancelled
            }

            var connection: HttpURLConnection? = null
            var unregisterCancel: (() -> Unit)? = null
            var jobCancelHandle: DisposableHandle? = null
            try {
                val url = URI(request.url).toURL()
                val conn =
                    (url.openConnection() as? HttpURLConnection)
                        ?: return@withContext SingleHopOutcome.TransportError(
                            "Không thể mở kết nối HTTP cho ${request.url}",
                        )
                connection = conn
                conn.instanceFollowRedirects = false
                conn.connectTimeout = request.connectTimeoutMs
                conn.readTimeout =
                    if (Build.VERSION.SDK_INT == 0) {
                        minOf(request.readTimeoutMs, READ_POLL_INTERVAL_MS).coerceAtLeast(1)
                    } else {
                        request.readTimeoutMs
                    }
                conn.useCaches = false
                conn.doInput = true
                conn.requestMethod = "GET"
                request.headers.forEach { (key, value) ->
                    conn.setRequestProperty(key, value)
                }
                request.rangeHeader?.takeIf { it.isNotBlank() }?.let { range ->
                    conn.setRequestProperty("Range", range)
                }

                unregisterCancel =
                    cancellation.onCancel {
                        disconnectAsync(conn)
                    }
                jobCancelHandle =
                    currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                        if (cause != null) {
                            disconnectAsync(conn)
                        }
                    }

                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    return@withContext SingleHopOutcome.Cancelled
                }

                val statusCode = conn.responseCode
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    return@withContext SingleHopOutcome.Cancelled
                }

                val headers =
                    SingleHopHeaders(
                        statusCode = statusCode,
                        location = conn.getHeaderField("Location"),
                        contentRange = conn.getHeaderField("Content-Range"),
                        contentLength = conn.contentLengthLong.takeIf { it >= 0L },
                    )

                val shouldStreamBody = onHeaders(headers)
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    return@withContext SingleHopOutcome.Cancelled
                }
                if (!shouldStreamBody) {
                    return@withContext SingleHopOutcome.Completed(headers = headers, bytesStreamed = 0L)
                }

                var streamed = 0L
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                conn.inputStream.use { input ->
                    var idleReadMs = 0L
                    while (!cancellation.isCancelled && currentCoroutineContext().isActive) {
                        val readStartNs = System.nanoTime()
                        val read =
                            try {
                                input.read(buffer)
                            } catch (timeout: SocketTimeoutException) {
                                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                                    return@withContext SingleHopOutcome.Cancelled
                                }
                                idleReadMs +=
                                    TimeUnit.NANOSECONDS
                                        .toMillis(System.nanoTime() - readStartNs)
                                        .coerceAtLeast(1L)
                                if (idleReadMs >= request.readTimeoutMs.toLong()) {
                                    throw timeout
                                }
                                continue
                            }
                        idleReadMs = 0L
                        if (read == -1) break
                        if (read == 0) continue
                        if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                            return@withContext SingleHopOutcome.Cancelled
                        }
                        onChunk(buffer, read)
                        streamed += read
                    }
                }
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    SingleHopOutcome.Cancelled
                } else {
                    SingleHopOutcome.Completed(headers = headers, bytesStreamed = streamed)
                }
            } catch (_: CancellationException) {
                SingleHopOutcome.Cancelled
            } catch (ex: Exception) {
                if (cancellation.isCancelled || !currentCoroutineContext().isActive) {
                    SingleHopOutcome.Cancelled
                } else {
                    SingleHopOutcome.TransportError(ex.message ?: ex.javaClass.simpleName)
                }
            } finally {
                unregisterCancel?.invoke()
                jobCancelHandle?.dispose()
                connection?.let { conn -> runCatching { conn.disconnect() } }
            }
        }

    private fun disconnectAsync(connection: HttpURLConnection) {
        disconnectScope.launch {
            runCatching { connection.disconnect() }
        }
    }
}

/**
 * Thin Android OS filesystem & hardware SHA-256 adapter behind [ModelPackStoragePort] (ADR-0008).
 */
class AndroidModelPackStorageAdapter(
    private val storageDir: File,
    private val freeStorageBytesProvider: () -> Long = {
        val target = if (storageDir.exists()) storageDir else storageDir.parentFile ?: storageDir
        runCatching { target.usableSpace }.getOrDefault(0L)
    },
) : ModelPackStoragePort {
    constructor(context: Context) : this(
        storageDir = File(context.filesDir, MODEL_PACKS_STORAGE_SUBDIR),
        freeStorageBytesProvider = {
            try {
                StatFs(context.filesDir.absolutePath).availableBytes
            } catch (_: Throwable) {
                0L
            }
        },
    )

    override fun freeStorageBytes(): Long = freeStorageBytesProvider().coerceAtLeast(0L)

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan {
        val installedIds = mutableSetOf<String>()
        val partialBytes = mutableMapOf<String, Long>()
        for (descriptor in descriptors) {
            if (installedFilePath(descriptor) != null) {
                installedIds.add(descriptor.id)
            } else {
                val partLen = partFileSize(descriptor)
                if (partLen > 0L) {
                    partialBytes[descriptor.id] = partLen
                }
            }
        }
        return ModelPackDiskScan(
            installedPackIds = installedIds,
            partialBytesByPackId = partialBytes,
        )
    }

    override fun partFileSize(descriptor: ModelPackDescriptor): Long {
        val part = partFile(descriptor)
        return if (part.isFile) part.length().coerceAtLeast(0L) else 0L
    }

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? =
        when (descriptor.archiveFormat) {
            ModelPackArchiveFormat.SINGLE_FILE -> {
                val target = installedFile(descriptor)
                if (target.isFile && target.length() > 0L) target.absolutePath else null
            }
            ModelPackArchiveFormat.ZIP_ARCHIVE -> installedDirectoryPath(descriptor)
        }

    override fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? {
        if (descriptor.archiveFormat != ModelPackArchiveFormat.ZIP_ARCHIVE) return null
        val dir = installedFile(descriptor)
        if (!dir.isDirectory) return null
        val markerSha = readVerifiedArchiveSha256(dir) ?: return null
        val expectedSha = descriptor.checksumSha256.trim()
        if (expectedSha.isEmpty() || !markerSha.equals(expectedSha, ignoreCase = true)) {
            return null
        }
        return dir.absolutePath
    }

    override fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter {
        storageDir.mkdirs()
        val clampedStart = startOffset.coerceAtLeast(0L)
        val raf = RandomAccessFile(partFile(descriptor), "rw")
        try {
            raf.setLength(clampedStart)
            raf.seek(clampedStart)
        } catch (ex: Throwable) {
            runCatching { raf.close() }
            throw ex
        }
        return object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) {
                raf.write(bytes, offset, length)
            }

            override fun sync() {
                raf.fd.sync()
            }

            override fun close() {
                raf.close()
            }
        }
    }

    override fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String? {
        if (cancellation.isCancelled) return null
        if (!fromPartFile && descriptor.archiveFormat == ModelPackArchiveFormat.ZIP_ARCHIVE) {
            val dir = installedFile(descriptor)
            if (!dir.isDirectory) return null
            return readVerifiedArchiveSha256(dir)
        }
        val target = if (fromPartFile) partFile(descriptor) else installedFile(descriptor)
        return computeFileSha256Hex(target, cancellation)
    }

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
        storageDir.mkdirs()
        return when (descriptor.archiveFormat) {
            ModelPackArchiveFormat.SINGLE_FILE -> {
                val source = partFile(descriptor)
                val target = installedFile(descriptor)
                atomicMoveReplacing(source = source, target = target)
                target.absolutePath
            }
            ModelPackArchiveFormat.ZIP_ARCHIVE -> commitZipArchivePart(descriptor)
        }
    }

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        if (deleteInstalled) {
            runCatching { installedFile(descriptor).deleteRecursively() }
            runCatching { stagingDir(descriptor).deleteRecursively() }
            runCatching { backupDir(descriptor).deleteRecursively() }
        }
        if (deletePart) {
            runCatching { partFile(descriptor).deleteRecursively() }
            runCatching { stagingDir(descriptor).deleteRecursively() }
        }
    }

    private fun installedFile(descriptor: ModelPackDescriptor): File = File(storageDir, descriptor.localFileName)

    private fun partFile(descriptor: ModelPackDescriptor): File = File(storageDir, "${descriptor.localFileName}.part")

    private fun stagingDir(descriptor: ModelPackDescriptor): File =
        File(storageDir, "${descriptor.localFileName}.extracting")

    private fun backupDir(descriptor: ModelPackDescriptor): File =
        File(storageDir, "${descriptor.localFileName}.replacing")

    private fun readVerifiedArchiveSha256(directory: File): String? {
        val marker = File(directory, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
        if (!marker.isFile) return null
        val text =
            runCatching {
                marker.readText(Charsets.UTF_8).trim().lowercase(Locale.US)
            }.getOrNull() ?: return null
        return text.takeIf { isValidSha256Hex(it) }
    }

    private fun isValidSha256Hex(value: String): Boolean =
        value.length == 64 && value.all { ch -> ch in '0'..'9' || ch in 'a'..'f' }

    private fun computeFileSha256Hex(
        target: File,
        cancellation: TransferCancellationToken = TransferCancellationToken(),
    ): String? {
        if (cancellation.isCancelled || !target.isFile) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(target).use { input ->
            while (true) {
                if (cancellation.isCancelled) return null
                val read = input.read(buffer)
                if (read == -1) break
                if (read > 0) {
                    digest.update(buffer, 0, read)
                }
            }
        }
        if (cancellation.isCancelled) return null
        return digest.digest().joinToString("") { byte -> "%02x".format(Locale.US, byte) }
    }

    private fun commitZipArchivePart(descriptor: ModelPackDescriptor): String {
        val source = partFile(descriptor)
        if (!source.isFile || source.length() <= 0L) {
            throw IOException("Missing part file: ${source.absolutePath}")
        }
        val partSha256 =
            computeFileSha256Hex(source)
                ?: throw IOException("Unable to hash archive part file: ${source.absolutePath}")

        val staging = stagingDir(descriptor)
        staging.deleteRecursively()
        if (!staging.mkdirs()) {
            throw IOException("Unable to create archive staging directory: ${staging.absolutePath}")
        }

        try {
            val baseExpectedBytes = (descriptor.extractedSizeBytes ?: descriptor.sizeBytes).coerceAtLeast(0L)
            val doubledLimit =
                if (baseExpectedBytes > Long.MAX_VALUE / 2L) Long.MAX_VALUE else baseExpectedBytes * 2L
            val maxUncompressedBytes = maxOf(doubledLimit, MIN_ZIP_UNCOMPRESSED_LIMIT_BYTES)
            extractZipSafely(
                archiveFile = source,
                stagingDir = staging,
                maxUncompressedBytes = maxUncompressedBytes,
            )
            val markerFile = File(staging, ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE)
            FileOutputStream(markerFile).use { out ->
                out.write(partSha256.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            val target = installedFile(descriptor)
            val backup = backupDir(descriptor)
            swapDirectoryAtomically(staging = staging, target = target, backup = backup)
            runCatching { source.delete() }
            return target.absolutePath
        } catch (error: Throwable) {
            runCatching { staging.deleteRecursively() }
            throw error
        }
    }

    private fun extractZipSafely(
        archiveFile: File,
        stagingDir: File,
        maxUncompressedBytes: Long,
    ) {
        // Validate EOCD + Central Directory up front so truncated or non-ZIP payloads fail closed.
        ZipFile(archiveFile).use { zipFile ->
            val declaredEntries = zipFile.size()
            if (declaredEntries <= 0) {
                throw IllegalArgumentException("ZIP archive contains no entries: ${archiveFile.name}")
            }
            if (declaredEntries > MAX_ZIP_ARCHIVE_ENTRIES) {
                throw SecurityException(
                    "ZIP archive entry count ($declaredEntries) exceeded safety limit ($MAX_ZIP_ARCHIVE_ENTRIES)",
                )
            }
        }

        val stagingCanonical = stagingDir.canonicalFile
        val stagingPrefix = stagingCanonical.path + File.separator
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var entryCount = 0
        var extractedFiles = 0
        var totalUncompressedBytes = 0L

        ZipInputStream(FileInputStream(archiveFile)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount += 1
                if (entryCount > MAX_ZIP_ARCHIVE_ENTRIES) {
                    throw SecurityException(
                        "ZIP archive entry count exceeded safety limit ($MAX_ZIP_ARCHIVE_ENTRIES)",
                    )
                }
                val rawName = entry.name
                val normalizedName = rawName.replace('\\', '/')
                if (normalizedName.isBlank() ||
                    normalizedName.startsWith("/") ||
                    normalizedName.contains(":") ||
                    normalizedName.contains('\u0000') ||
                    normalizedName.split('/').any { segment -> segment == ".." }
                ) {
                    throw SecurityException("Zip-slip entry rejected: $rawName")
                }

                val destFile = File(stagingCanonical, normalizedName)
                val destCanonical = destFile.canonicalFile
                val isInsideStaging =
                    destCanonical.path == stagingCanonical.path ||
                        destCanonical.path.startsWith(stagingPrefix)
                if (!isInsideStaging) {
                    throw SecurityException("Zip-slip canonical path escaped staging dir: $rawName")
                }
                if (destCanonical.name == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE ||
                    normalizedName.split('/').any { segment ->
                        segment == ModelPackStoragePort.VERIFIED_ARCHIVE_MARKER_FILE
                    }
                ) {
                    throw SecurityException("Reserved marker file entry rejected: $rawName")
                }

                if (entry.isDirectory) {
                    if (!destCanonical.exists() && !destCanonical.mkdirs()) {
                        throw IOException("Failed to create archive directory: ${destCanonical.absolutePath}")
                    }
                } else {
                    val parentDir = destCanonical.parentFile
                    if (parentDir != null && !parentDir.exists() && !parentDir.mkdirs()) {
                        throw IOException("Failed to create parent directory: ${parentDir.absolutePath}")
                    }
                    if (Files.isSymbolicLink(destCanonical.toPath())) {
                        throw SecurityException("Symlink entry rejected during archive extraction: $rawName")
                    }
                    FileOutputStream(destCanonical).use { out ->
                        while (true) {
                            val read = zis.read(buffer)
                            if (read == -1) break
                            if (read > 0) {
                                totalUncompressedBytes += read.toLong()
                                if (totalUncompressedBytes > maxUncompressedBytes) {
                                    throw SecurityException(
                                        "ZIP archive uncompressed size exceeded safety limit " +
                                            "($maxUncompressedBytes bytes)",
                                    )
                                }
                                out.write(buffer, 0, read)
                            }
                        }
                    }
                    extractedFiles += 1
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        if (extractedFiles <= 0) {
            throw IllegalArgumentException("ZIP archive contained zero extractable files: ${archiveFile.name}")
        }
    }

    private fun swapDirectoryAtomically(
        staging: File,
        target: File,
        backup: File,
    ) {
        var movedOldToBackup = false
        if (target.exists()) {
            backup.deleteRecursively()
            movePath(source = target, target = backup)
            movedOldToBackup = true
        }
        try {
            movePath(source = staging, target = target)
        } catch (error: Throwable) {
            if (movedOldToBackup && backup.exists() && !target.exists()) {
                runCatching { movePath(source = backup, target = target) }
            }
            throw error
        }
        if (movedOldToBackup) {
            runCatching { backup.deleteRecursively() }
        }
    }

    private fun movePath(
        source: File,
        target: File,
    ) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to standard same-volume rename.
        } catch (_: UnsupportedOperationException) {
            // Fall through to standard same-volume rename.
        }
        Files.move(source.toPath(), target.toPath())
    }

    private fun atomicMoveReplacing(
        source: File,
        target: File,
    ) {
        if (!source.isFile) {
            throw IOException("Missing part file: ${source.absolutePath}")
        }
        // minSdk = 26 guarantees java.nio.file.Files.move availability on all supported Android devices.
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            return
        } catch (_: AtomicMoveNotSupportedException) {
            // Fall through to non-atomic REPLACE_EXISTING move without deleting target first.
        } catch (_: UnsupportedOperationException) {
            // Fall through to non-atomic REPLACE_EXISTING move without deleting target first.
        }
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
    }
}

/**
 * Thin Android benchmark & hardware capability adapter behind [ModelPackBenchmarkPort] (ADR-0008).
 */
class AndroidModelPackBenchmarkAdapter(
    private val deviceProbe: () -> DeviceCapabilities?,
    private val benchmarkRunner: suspend (modelFile: File, packId: String) -> OfflineBenchmarkMetrics?,
) : ModelPackBenchmarkPort {
    constructor(
        deviceProbe: AndroidDeviceCapabilityProbe,
        benchmarkRunner: suspend (modelFile: File, packId: String) -> OfflineBenchmarkMetrics?,
    ) : this(
        deviceProbe = {
            try {
                deviceProbe.probe()
            } catch (_: Throwable) {
                null
            }
        },
        benchmarkRunner = benchmarkRunner,
    )

    override fun probeDeviceCapabilities(): DeviceCapabilities? = runCatching { deviceProbe() }.getOrNull()

    override suspend fun runBenchmark(
        packId: String,
        installedFilePath: String,
        cancellation: TransferCancellationToken,
    ): OfflineBenchmarkMetrics? {
        if (cancellation.isCancelled) return null
        val file = File(installedFilePath)
        if (!file.isFile || file.length() <= 0L) return null
        return try {
            benchmarkRunner(file, packId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }
}
