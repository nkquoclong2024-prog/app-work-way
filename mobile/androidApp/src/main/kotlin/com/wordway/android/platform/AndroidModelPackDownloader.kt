package com.wordway.android.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.CoreResult
import com.wordway.shared.core.ModelPack
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.WordwayViewModel
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.NetworkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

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

enum class TransferPhase {
    IDLE,
    DOWNLOADING,
    VERIFYING,
}

data class PackTransferMetrics(
    val packId: String,
    val bytesPerSecond: Long = 0L,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val phase: TransferPhase = TransferPhase.IDLE,
    val errorMessage: String? = null,
) {
    val progressFraction: Float
        get() =
            if (totalBytes <= 0L) {
                0f
            } else {
                (downloadedBytes.toDouble() / totalBytes.toDouble())
                    .toFloat()
                    .coerceIn(0f, 1f)
            }
}

/**
 * Thin state-transition bridge between [AndroidModelPackDownloader] and KMP [WordwayViewModel].
 */
interface ModelPackTransferStateSink {
    fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy,
    ): CoreResult<ModelPack>

    fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack>

    fun pauseModelPackDownload(packId: String): CoreResult<ModelPack>

    fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack>

    fun failModelPackDownload(
        packId: String,
        reason: String,
    ): CoreResult<ModelPack>

    fun removeModelPack(packId: String): CoreResult<Unit>
}

class ViewModelModelPackStateSink(
    private val viewModel: WordwayViewModel,
) : ModelPackTransferStateSink {
    override fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy,
    ): CoreResult<ModelPack> =
        viewModel.startModelPackDownload(
            packId = packId,
            freeStorageBytes = freeStorageBytes,
            networkPolicy = networkPolicy,
        )

    override fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): CoreResult<ModelPack> =
        viewModel.updateModelPackProgress(
            packId = packId,
            downloadedBytes = downloadedBytes,
        )

    override fun pauseModelPackDownload(packId: String): CoreResult<ModelPack> =
        viewModel.pauseModelPackDownload(packId)

    override fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): CoreResult<ModelPack> =
        viewModel.completeModelPackDownload(
            packId = packId,
            actualChecksumSha256 = actualChecksumSha256,
        )

    override fun failModelPackDownload(
        packId: String,
        reason: String,
    ): CoreResult<ModelPack> =
        viewModel.failModelPackDownload(
            packId = packId,
            reason = reason,
        )

    override fun removeModelPack(packId: String): CoreResult<Unit> = viewModel.removeModelPack(packId)
}

/**
 * Real resumable HTTP Range ModelPack downloader for Android (Ticket #65, PRD F-27/F-28).
 *
 * Features:
 * - Stores files under `File(context.filesDir, "model_packs")` (injectable `storageDir` for JVM tests).
 * - Manually follows up to 8 HTTP redirects (`301`/`302`/`303`/`307`/`308`) preserving `Range` headers
 *   across Hugging Face CDN hops.
 * - Streams 64 KB chunks into `<localFileName>.part` with throttled progress & smoothed speed telemetry.
 * - Verifies SHA-256 over the completed `.part` file before atomically renaming to `<localFileName>`.
 */
class AndroidModelPackDownloader(
    private val storageDir: File,
    val mirrorBaseUrl: String = "",
    private val connectivityChecker: ConnectivityChecker = ConnectivityChecker { true },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val progressEmitIntervalMs: Long = DEFAULT_PROGRESS_EMIT_INTERVAL_MS,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
) {
    constructor(
        context: Context,
        mirrorBaseUrl: String = "",
    ) : this(
        storageDir = File(context.filesDir, STORAGE_SUBDIR),
        mirrorBaseUrl = mirrorBaseUrl,
        connectivityChecker = AndroidConnectivityChecker(context.applicationContext),
    )

    private val _transferMetrics = MutableStateFlow<Map<String, PackTransferMetrics>>(emptyMap())
    val transferMetrics: StateFlow<Map<String, PackTransferMetrics>> = _transferMetrics.asStateFlow()

    private val _allowCellularDownload = MutableStateFlow(false)
    val allowCellularDownload: StateFlow<Boolean> = _allowCellularDownload.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeConnections = ConcurrentHashMap<String, HttpURLConnection>()
    private val pausedPacks = ConcurrentHashMap.newKeySet<String>()
    private val removedPacks = ConcurrentHashMap.newKeySet<String>()
    private val packLocks = ConcurrentHashMap<String, Any>()
    private val shuttingDown = AtomicBoolean(false)

    fun setAllowCellularDownload(allowed: Boolean) {
        _allowCellularDownload.value = allowed
    }

    fun isOnWifi(): Boolean = connectivityChecker.isOnWifi()

    fun installedModelFile(descriptor: ModelPackDescriptor): File? {
        val target = File(storageDir, descriptor.localFileName)
        return if (target.isFile && target.length() > 0L) target else null
    }

    fun partFile(descriptor: ModelPackDescriptor): File = File(storageDir, "${descriptor.localFileName}.part")

    /**
     * Scans [storageDir] for existing `.litertlm` files (installed pack IDs) and `.part` files
     * (partial byte counts) so startup reconciliation aligns SQLite state with real disk files.
     */
    fun scanDiskState(
        descriptors: List<ModelPackDescriptor> = ModelPackCatalog.entries,
    ): Pair<Set<String>, Map<String, Long>> {
        val installedIds = mutableSetOf<String>()
        val partialBytes = mutableMapOf<String, Long>()
        for (descriptor in descriptors) {
            if (installedModelFile(descriptor) != null) {
                installedIds.add(descriptor.id)
            } else {
                val part = partFile(descriptor)
                if (part.isFile && part.length() > 0L) {
                    partialBytes[descriptor.id] = part.length()
                }
            }
        }
        return installedIds to partialBytes
    }

    fun startOrResume(
        descriptor: ModelPackDescriptor,
        viewModel: WordwayViewModel,
        freeStorageBytes: Long,
        allowCellularDownload: Boolean = _allowCellularDownload.value,
    ): Job =
        startOrResume(
            descriptor = descriptor,
            stateSink = ViewModelModelPackStateSink(viewModel),
            freeStorageBytes = freeStorageBytes,
            allowCellularDownload = allowCellularDownload,
        )

    fun startOrResume(
        descriptor: ModelPackDescriptor,
        stateSink: ModelPackTransferStateSink,
        freeStorageBytes: Long,
        allowCellularDownload: Boolean = _allowCellularDownload.value,
    ): Job {
        val existingJob = activeJobs[descriptor.id]
        if (existingJob != null && existingJob.isActive) {
            return existingJob
        }

        val resolvedUrl = descriptor.resolveDownloadUrl(mirrorBaseUrl)
        if (resolvedUrl == null) {
            val notice =
                descriptor.customMirrorNoticeVi
                    ?: "Gói model này cần máy chủ mirror nội bộ để tải về."
            stateSink.failModelPackDownload(descriptor.id, notice)
            setMetrics(
                PackTransferMetrics(
                    packId = descriptor.id,
                    downloadedBytes = 0L,
                    totalBytes = descriptor.sizeBytes,
                    phase = TransferPhase.IDLE,
                    errorMessage = notice,
                ),
            )
            return completedJob()
        }

        val networkPolicy =
            NetworkPolicy(
                isOnWifi = connectivityChecker.isOnWifi(),
                allowCellularDownload = allowCellularDownload,
            )
        val startResult =
            stateSink.startModelPackDownload(
                packId = descriptor.id,
                freeStorageBytes = freeStorageBytes,
                networkPolicy = networkPolicy,
            )
        when (startResult) {
            is CoreResult.Failure -> {
                val message = describeCoreErrorVi(startResult.error)
                setMetrics(
                    PackTransferMetrics(
                        packId = descriptor.id,
                        downloadedBytes = existingPartLength(descriptor),
                        totalBytes = descriptor.sizeBytes,
                        phase = TransferPhase.IDLE,
                        errorMessage = message,
                    ),
                )
                return completedJob()
            }
            is CoreResult.Success -> {
                if (startResult.value.status == ModelPackStatus.INSTALLED && installedModelFile(descriptor) != null) {
                    clearMetrics(descriptor.id)
                    return completedJob()
                }
            }
        }

        pausedPacks.remove(descriptor.id)
        removedPacks.remove(descriptor.id)
        shuttingDown.set(false)

        val job =
            scope.launch(ioDispatcher) {
                executeTransfer(
                    descriptor = descriptor,
                    initialUrl = resolvedUrl,
                    stateSink = stateSink,
                )
            }
        activeJobs[descriptor.id] = job
        job.invokeOnCompletion {
            activeJobs.remove(descriptor.id, job)
        }
        return job
    }

    fun pause(
        packId: String,
        viewModel: WordwayViewModel,
    ) {
        pause(packId = packId, stateSink = ViewModelModelPackStateSink(viewModel))
    }

    fun pause(
        packId: String,
        stateSink: ModelPackTransferStateSink,
    ) {
        pausedPacks.add(packId)
        val job = activeJobs.remove(packId)
        activeConnections.remove(packId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        if (job != null && job.isActive) {
            job.cancel()
        } else {
            synchronized(lockFor(packId)) {
                stateSink.pauseModelPackDownload(packId)
            }
            _transferMetrics.update { current ->
                val prev = current[packId] ?: return@update current
                current + (packId to prev.copy(bytesPerSecond = 0L, phase = TransferPhase.IDLE, errorMessage = null))
            }
        }
    }

    fun removePack(
        descriptor: ModelPackDescriptor,
        viewModel: WordwayViewModel,
    ) {
        removePack(descriptor = descriptor, stateSink = ViewModelModelPackStateSink(viewModel))
    }

    fun removePack(
        descriptor: ModelPackDescriptor,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        removedPacks.add(packId)
        pausedPacks.remove(packId)
        val job = activeJobs.remove(packId)
        activeConnections.remove(packId)?.let { conn ->
            runCatching { conn.disconnect() }
        }
        job?.cancel()

        synchronized(lockFor(packId)) {
            deletePackFiles(descriptor)
            clearMetrics(packId)
            stateSink.removeModelPack(packId)
        }
    }

    fun cancelAll() {
        shuttingDown.set(true)
        val jobs = activeJobs.values.toList()
        activeJobs.clear()
        val connections = activeConnections.values.toList()
        activeConnections.clear()
        connections.forEach { conn -> runCatching { conn.disconnect() } }
        jobs.forEach { it.cancel() }
    }

    private suspend fun executeTransfer(
        descriptor: ModelPackDescriptor,
        initialUrl: String,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        storageDir.mkdirs()
        val tempPartFile = partFile(descriptor)
        var initialOffset = if (tempPartFile.isFile) tempPartFile.length().coerceAtLeast(0L) else 0L
        if (initialOffset > descriptor.sizeBytes && descriptor.sizeBytes > 0L) {
            tempPartFile.delete()
            initialOffset = 0L
        }

        var connection: HttpURLConnection? = null
        try {
            setMetrics(
                PackTransferMetrics(
                    packId = packId,
                    bytesPerSecond = 0L,
                    downloadedBytes = initialOffset,
                    totalBytes = descriptor.sizeBytes,
                    phase = TransferPhase.DOWNLOADING,
                    errorMessage = null,
                ),
            )

            var downloaded = initialOffset
            var effectiveTotal = descriptor.sizeBytes
            var alreadyCompleteOnDisk = false

            if (descriptor.sizeBytes > 0L && initialOffset == descriptor.sizeBytes) {
                alreadyCompleteOnDisk = true
            }

            if (!alreadyCompleteOnDisk) {
                val opened = openWithRedirects(initialUrl = initialUrl, rangeOffset = initialOffset, packId = packId)
                connection = opened
                val statusCode = opened.responseCode

                when (statusCode) {
                    HttpURLConnection.HTTP_PARTIAL -> {
                        val rangeHeader = opened.getHeaderField("Content-Range")
                        val parsedRange = parseContentRange(rangeHeader)
                        val writeOffset =
                            when {
                                parsedRange == null -> initialOffset
                                parsedRange.start == initialOffset -> initialOffset
                                parsedRange.start == 0L -> 0L
                                else -> throw IOException("Máy chủ trả về Content-Range không khớp ($rangeHeader)")
                            }
                        val contentLen = opened.contentLengthLong
                        effectiveTotal =
                            parsedRange?.total?.takeIf { it > 0L }
                                ?: contentLen.takeIf { it > 0L }?.let { writeOffset + it }
                                ?: descriptor.sizeBytes
                        downloaded =
                            streamResponseToPartFile(
                                descriptor = descriptor,
                                connection = opened,
                                partFile = tempPartFile,
                                startOffset = writeOffset,
                                totalBytes = effectiveTotal,
                                stateSink = stateSink,
                            )
                    }
                    HttpURLConnection.HTTP_OK -> {
                        val contentLen = opened.contentLengthLong
                        effectiveTotal = contentLen.takeIf { it > 0L } ?: descriptor.sizeBytes
                        downloaded =
                            streamResponseToPartFile(
                                descriptor = descriptor,
                                connection = opened,
                                partFile = tempPartFile,
                                startOffset = 0L,
                                totalBytes = effectiveTotal,
                                stateSink = stateSink,
                            )
                    }
                    HTTP_RANGE_NOT_SATISFIABLE -> {
                        if (initialOffset > 0L && initialOffset == descriptor.sizeBytes) {
                            downloaded = initialOffset
                        } else {
                            tempPartFile.delete()
                            throw IOException("Dải byte tải tiếp không hợp lệ (HTTP 416)")
                        }
                    }
                    else -> {
                        val errMsg = "Máy chủ trả về lỗi HTTP $statusCode — nhấn thử lại."
                        recordFailure(descriptor, tempPartFile, errMsg, stateSink)
                        return
                    }
                }
            }

            if (removedPacks.contains(packId)) {
                deletePackFiles(descriptor)
                return
            }
            if (pausedPacks.contains(packId) || !coroutineContext.isActive) {
                recordPause(descriptor, tempPartFile, effectiveTotal, stateSink)
                return
            }
            if (effectiveTotal > 0L && downloaded < effectiveTotal) {
                throw IOException("Kết nối kết thúc sớm ($downloaded/$effectiveTotal byte)")
            }

            // Verification phase
            setMetrics(
                PackTransferMetrics(
                    packId = packId,
                    bytesPerSecond = 0L,
                    downloadedBytes = downloaded,
                    totalBytes = effectiveTotal,
                    phase = TransferPhase.VERIFYING,
                    errorMessage = null,
                ),
            )

            val actualSha256 = computeSha256Hex(tempPartFile)
            if (removedPacks.contains(packId)) {
                deletePackFiles(descriptor)
                return
            }
            if (pausedPacks.contains(packId) || !coroutineContext.isActive) {
                recordPause(descriptor, tempPartFile, effectiveTotal, stateSink)
                return
            }

            if (actualSha256.equals(descriptor.checksumSha256.trim(), ignoreCase = true)) {
                val targetFile = File(storageDir, descriptor.localFileName)
                atomicMoveReplacing(source = tempPartFile, target = targetFile)
                synchronized(lockFor(packId)) {
                    if (!removedPacks.contains(packId) && !shuttingDown.get()) {
                        stateSink.completeModelPackDownload(packId, actualSha256)
                        clearMetrics(packId)
                    }
                }
            } else {
                tempPartFile.delete()
                val mismatchMsg = "Tệp tải về bị lỗi kiểm tra SHA-256 — nhấn thử lại."
                synchronized(lockFor(packId)) {
                    if (!removedPacks.contains(packId) && !shuttingDown.get()) {
                        stateSink.updateModelPackProgress(packId, 0L)
                        stateSink.failModelPackDownload(packId, mismatchMsg)
                        setMetrics(
                            PackTransferMetrics(
                                packId = packId,
                                bytesPerSecond = 0L,
                                downloadedBytes = 0L,
                                totalBytes = descriptor.sizeBytes,
                                phase = TransferPhase.IDLE,
                                errorMessage = mismatchMsg,
                            ),
                        )
                    }
                }
            }
        } catch (_: CancellationException) {
            handleStopOrRemoval(descriptor, tempPartFile, stateSink)
        } catch (ex: IOException) {
            if (shuttingDown.get() ||
                removedPacks.contains(packId) ||
                pausedPacks.contains(packId) ||
                !coroutineContext.isActive
            ) {
                handleStopOrRemoval(descriptor, tempPartFile, stateSink)
            } else {
                val reason = "Mất kết nối khi tải (${ex.message ?: "lỗi mạng"}) — nhấn tiếp tục tải."
                recordFailure(descriptor, tempPartFile, reason, stateSink)
            }
        } catch (ex: Exception) {
            if (shuttingDown.get() ||
                removedPacks.contains(packId) ||
                pausedPacks.contains(packId) ||
                !coroutineContext.isActive
            ) {
                handleStopOrRemoval(descriptor, tempPartFile, stateSink)
            } else {
                val reason = "Lỗi tải gói (${ex.message ?: "không xác định"}) — nhấn thử lại."
                recordFailure(descriptor, tempPartFile, reason, stateSink)
            }
        } finally {
            connection?.let { conn ->
                activeConnections.remove(packId, conn)
                runCatching { conn.disconnect() }
            }
            if (removedPacks.contains(packId)) {
                deletePackFiles(descriptor)
            }
        }
    }

    private fun openWithRedirects(
        initialUrl: String,
        rangeOffset: Long,
        packId: String,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.useCaches = false
            connection.doInput = true
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (rangeOffset > 0L) {
                connection.setRequestProperty("Range", "bytes=$rangeOffset-")
            }
            activeConnections[packId] = connection

            val code = connection.responseCode
            if (code in REDIRECT_STATUS_CODES) {
                val location = connection.getHeaderField("Location")?.trim()
                activeConnections.remove(packId, connection)
                connection.disconnect()
                if (location.isNullOrEmpty()) {
                    throw IOException("Phản hồi chuyển hướng HTTP $code thiếu Location header")
                }
                if (hop == MAX_REDIRECTS) {
                    throw IOException("Quá số lần chuyển hướng tối đa ($MAX_REDIRECTS)")
                }
                currentUrl = URI(currentUrl).resolve(location).toString()
                continue
            }
            return connection
        }
        throw IOException("Quá số lần chuyển hướng tối đa ($MAX_REDIRECTS)")
    }

    private suspend fun streamResponseToPartFile(
        descriptor: ModelPackDescriptor,
        connection: HttpURLConnection,
        partFile: File,
        startOffset: Long,
        totalBytes: Long,
        stateSink: ModelPackTransferStateSink,
    ): Long {
        val packId = descriptor.id
        var downloaded = startOffset
        val buffer = ByteArray(STREAM_BUFFER_BYTES)

        RandomAccessFile(partFile, "rw").use { raf ->
            raf.setLength(startOffset)
            raf.seek(startOffset)

            connection.inputStream.use { input ->
                var windowStartNs = System.nanoTime()
                var windowBytes = 0L
                var smoothedBps = 0L
                var lastEmitMs = System.currentTimeMillis()

                while (coroutineContext.isActive && !pausedPacks.contains(packId) && !removedPacks.contains(packId)) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (read == 0) continue

                    raf.write(buffer, 0, read)
                    downloaded += read
                    windowBytes += read

                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastEmitMs >= progressEmitIntervalMs) {
                        val nowNs = System.nanoTime()
                        val elapsedNs = (nowNs - windowStartNs).coerceAtLeast(1L)
                        val instantBps = (windowBytes * 1_000_000_000L) / elapsedNs
                        smoothedBps =
                            if (smoothedBps == 0L) {
                                instantBps
                            } else {
                                (smoothedBps * 6L + instantBps * 4L) / 10L
                            }
                        setMetrics(
                            PackTransferMetrics(
                                packId = packId,
                                bytesPerSecond = smoothedBps,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                phase = TransferPhase.DOWNLOADING,
                                errorMessage = null,
                            ),
                        )
                        synchronized(lockFor(packId)) {
                            if (!pausedPacks.contains(packId) &&
                                !removedPacks.contains(packId) &&
                                !shuttingDown.get()
                            ) {
                                val clamped = downloaded.coerceIn(0L, descriptor.sizeBytes)
                                stateSink.updateModelPackProgress(packId, clamped)
                            }
                        }
                        windowStartNs = nowNs
                        windowBytes = 0L
                        lastEmitMs = nowMs
                    }
                }
            }
            raf.fd.sync()
        }

        if (!pausedPacks.contains(packId) && !removedPacks.contains(packId) && coroutineContext.isActive) {
            synchronized(lockFor(packId)) {
                if (!pausedPacks.contains(packId) && !removedPacks.contains(packId) && !shuttingDown.get()) {
                    val clamped = downloaded.coerceIn(0L, descriptor.sizeBytes)
                    stateSink.updateModelPackProgress(packId, clamped)
                }
            }
        }
        return downloaded
    }

    private suspend fun computeSha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        FileInputStream(file).use { input ->
            while (coroutineContext.isActive) {
                val read = input.read(buffer)
                if (read == -1) break
                if (read > 0) {
                    digest.update(buffer, 0, read)
                }
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(Locale.US, byte) }
    }

    private fun atomicMoveReplacing(
        source: File,
        target: File,
    ) {
        if (target.exists()) {
            target.delete()
        }
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            if (!source.renameTo(target)) {
                source.copyTo(target, overwrite = true)
                source.delete()
            }
        }
    }

    private fun handleStopOrRemoval(
        descriptor: ModelPackDescriptor,
        partFile: File,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get()) return
        if (removedPacks.contains(packId)) {
            deletePackFiles(descriptor)
            clearMetrics(packId)
            return
        }
        if (pausedPacks.contains(packId)) {
            recordPause(descriptor, partFile, descriptor.sizeBytes, stateSink)
        }
    }

    private fun recordPause(
        descriptor: ModelPackDescriptor,
        partFile: File,
        totalBytes: Long,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get() || removedPacks.contains(packId)) return
        val savedBytes = if (partFile.isFile) partFile.length().coerceIn(0L, descriptor.sizeBytes) else 0L
        synchronized(lockFor(packId)) {
            if (!removedPacks.contains(packId) && !shuttingDown.get()) {
                stateSink.updateModelPackProgress(packId, savedBytes)
                stateSink.pauseModelPackDownload(packId)
                setMetrics(
                    PackTransferMetrics(
                        packId = packId,
                        bytesPerSecond = 0L,
                        downloadedBytes = savedBytes,
                        totalBytes = totalBytes.takeIf { it > 0L } ?: descriptor.sizeBytes,
                        phase = TransferPhase.IDLE,
                        errorMessage = null,
                    ),
                )
            }
        }
    }

    private fun recordFailure(
        descriptor: ModelPackDescriptor,
        partFile: File,
        reason: String,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get() || removedPacks.contains(packId)) return
        val savedBytes = if (partFile.isFile) partFile.length().coerceIn(0L, descriptor.sizeBytes) else 0L
        synchronized(lockFor(packId)) {
            if (!removedPacks.contains(packId) && !shuttingDown.get()) {
                if (savedBytes > 0L) {
                    stateSink.updateModelPackProgress(packId, savedBytes)
                }
                stateSink.failModelPackDownload(packId, reason)
                setMetrics(
                    PackTransferMetrics(
                        packId = packId,
                        bytesPerSecond = 0L,
                        downloadedBytes = savedBytes,
                        totalBytes = descriptor.sizeBytes,
                        phase = TransferPhase.IDLE,
                        errorMessage = reason,
                    ),
                )
            }
        }
    }

    private fun deletePackFiles(descriptor: ModelPackDescriptor) {
        runCatching { File(storageDir, descriptor.localFileName).delete() }
        runCatching { partFile(descriptor).delete() }
    }

    private fun existingPartLength(descriptor: ModelPackDescriptor): Long {
        val part = partFile(descriptor)
        return if (part.isFile) part.length().coerceAtLeast(0L) else 0L
    }

    private fun setMetrics(metrics: PackTransferMetrics) {
        _transferMetrics.update { current -> current + (metrics.packId to metrics) }
    }

    private fun clearMetrics(packId: String) {
        _transferMetrics.update { current -> current - packId }
    }

    private fun lockFor(packId: String): Any = packLocks.computeIfAbsent(packId) { Any() }

    private fun completedJob(): Job = Job().apply { complete() }

    private data class ParsedContentRange(
        val start: Long,
        val end: Long?,
        val total: Long?,
    )

    companion object {
        const val STORAGE_SUBDIR = "model_packs"
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val DEFAULT_PROGRESS_EMIT_INTERVAL_MS = 350L
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val MAX_REDIRECTS = 8
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val USER_AGENT = "Wordway/1.0.0"
        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)

        private fun parseContentRange(header: String?): ParsedContentRange? {
            if (header.isNullOrBlank()) return null
            val trimmed = header.trim()
            if (!trimmed.startsWith("bytes ", ignoreCase = true)) return null
            val spec = trimmed.substring(6).trim()
            val slashIdx = spec.indexOf('/')
            if (slashIdx <= 0) return null
            val rangePart = spec.substring(0, slashIdx).trim()
            val totalPart = spec.substring(slashIdx + 1).trim()
            val dashIdx = rangePart.indexOf('-')
            if (dashIdx <= 0) return null
            val start = rangePart.substring(0, dashIdx).toLongOrNull() ?: return null
            val end = rangePart.substring(dashIdx + 1).toLongOrNull()
            val total = if (totalPart == "*") null else totalPart.toLongOrNull()
            return ParsedContentRange(start = start, end = end, total = total)
        }

        private fun describeCoreErrorVi(error: CoreError): String =
            when (error) {
                is CoreError.WifiRequiredForModelPack ->
                    "Cần kết nối Wi-Fi để tải gói model (hoặc bật tùy chọn cho phép tải qua 4G/5G)."
                is CoreError.InsufficientStorageForModelPack -> {
                    val neededMb = String.format(Locale.US, "%.1f", error.requiredBytes.toDouble() / (1024.0 * 1024.0))
                    "Bộ nhớ trống không đủ để tải gói model (cần thêm $neededMb MB)."
                }
                else -> "Không thể bắt đầu tải gói model."
            }
    }
}
