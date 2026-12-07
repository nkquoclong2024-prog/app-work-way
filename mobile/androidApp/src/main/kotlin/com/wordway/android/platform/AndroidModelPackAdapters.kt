package com.wordway.android.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.StatFs
import com.wordway.shared.core.packs.DeviceCapabilities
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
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

private const val STREAM_BUFFER_BYTES = 64 * 1024
private const val READ_POLL_INTERVAL_MS = 250
private const val MODEL_PACKS_STORAGE_SUBDIR = "model_packs"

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
) : ModelPackTransferPort {
    constructor(context: Context) : this(
        connectivityChecker = AndroidConnectivityChecker(context.applicationContext),
    )

    private val disconnectScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? {
        val target = installedFile(descriptor)
        return if (target.isFile && target.length() > 0L) target.absolutePath else null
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
        val target = if (fromPartFile) partFile(descriptor) else installedFile(descriptor)
        if (!target.isFile) return null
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

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
        storageDir.mkdirs()
        val source = partFile(descriptor)
        val target = installedFile(descriptor)
        atomicMoveReplacing(source = source, target = target)
        return target.absolutePath
    }

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        if (deleteInstalled) {
            runCatching { installedFile(descriptor).delete() }
        }
        if (deletePart) {
            runCatching { partFile(descriptor).delete() }
        }
    }

    private fun installedFile(descriptor: ModelPackDescriptor): File = File(storageDir, descriptor.localFileName)

    private fun partFile(descriptor: ModelPackDescriptor): File = File(storageDir, "${descriptor.localFileName}.part")

    private fun isJavaNioMoveAvailable(): Boolean =
        Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    private fun atomicMoveReplacing(
        source: File,
        target: File,
    ) {
        if (!source.isFile) {
            throw IOException("Missing part file: ${source.absolutePath}")
        }
        if (isJavaNioMoveAvailable()) {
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
            return
        }

        // API 24-25 fallback: POSIX renameTo overwrites target without pre-deleting; recover backup on failure.
        if (!source.renameTo(target)) {
            val backup = File(target.parentFile, "${target.name}.bak")
            val backedUp = target.exists() && target.renameTo(backup)
            try {
                if (!source.renameTo(target)) {
                    source.copyTo(target, overwrite = true)
                    source.delete()
                }
                if (backedUp) {
                    backup.delete()
                }
            } catch (ex: Exception) {
                if (backedUp && !target.exists()) {
                    backup.renameTo(target)
                }
                throw ex
            }
        }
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
