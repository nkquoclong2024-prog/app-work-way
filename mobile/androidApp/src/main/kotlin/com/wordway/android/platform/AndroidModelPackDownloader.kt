package com.wordway.android.platform

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.wordway.shared.core.CoreError
import com.wordway.shared.core.ModelPackMutationOutcome
import com.wordway.shared.core.ModelPackRemoveOutcome
import com.wordway.shared.core.ModelPackStatus
import com.wordway.shared.core.ModelPacksModule
import com.wordway.shared.core.packs.ModelPackCatalog
import com.wordway.shared.core.packs.ModelPackDescriptor
import com.wordway.shared.core.packs.ModelPackDownloadSnapshot
import com.wordway.shared.core.packs.NetworkPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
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

/**
 * Thin state-transition bridge between [AndroidModelPackDownloader] and KMP [ModelPacksModule].
 */
interface ModelPackTransferStateSink {
    fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy,
    ): ModelPackMutationOutcome

    fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): ModelPackMutationOutcome

    fun pauseModelPackDownload(packId: String): ModelPackMutationOutcome

    fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): ModelPackMutationOutcome

    fun failModelPackDownload(
        packId: String,
        reason: String,
    ): ModelPackMutationOutcome

    fun removeModelPack(packId: String): ModelPackRemoveOutcome
}

class ModelPacksModuleStateSink(
    private val modelPacks: ModelPacksModule,
) : ModelPackTransferStateSink {
    override fun startModelPackDownload(
        packId: String,
        freeStorageBytes: Long,
        networkPolicy: NetworkPolicy,
    ): ModelPackMutationOutcome =
        modelPacks.startDownload(
            packId = packId,
            freeStorageBytes = freeStorageBytes,
            networkPolicy = networkPolicy,
        )

    override fun updateModelPackProgress(
        packId: String,
        downloadedBytes: Long,
    ): ModelPackMutationOutcome =
        modelPacks.updateDownloadProgress(
            packId = packId,
            downloadedBytes = downloadedBytes,
        )

    override fun pauseModelPackDownload(packId: String): ModelPackMutationOutcome = modelPacks.pauseDownload(packId)

    override fun completeModelPackDownload(
        packId: String,
        actualChecksumSha256: String,
    ): ModelPackMutationOutcome =
        modelPacks.completeDownload(
            packId = packId,
            actualChecksumSha256 = actualChecksumSha256,
        )

    override fun failModelPackDownload(
        packId: String,
        reason: String,
    ): ModelPackMutationOutcome =
        modelPacks.failDownload(
            packId = packId,
            reason = reason,
        )

    override fun removeModelPack(packId: String): ModelPackRemoveOutcome = modelPacks.removePack(packId)
}

/**
 * Real resumable HTTP Range ModelPack downloader for Android (Ticket #65, PRD F-27/F-28).
 *
 * Features:
 * - Stores files under `File(context.filesDir, "model_packs")` (injectable `storageDir` for JVM tests).
 * - Manually follows up to 8 HTTP(S) redirects (`301`/`302`/`303`/`307`/`308`), rejecting non-HTTP(S)
 *   schemes and preserving `Range` headers across Hugging Face CDN hops.
 * - Streams 64 KB chunks into `<localFileName>.part` with throttled progress & smoothed speed telemetry
 *   exposed via canonical shared [ModelPackDownloadSnapshot].
 * - Verifies SHA-256 over the completed `.part` file before atomically replacing `<localFileName>`.
 * - Serializes all [ModelPackTransferStateSink] mutations through [sinkLock] and guards active jobs +
 *   per-pack transfer tokens atomically under [jobsLock].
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

    private val _transferMetrics = MutableStateFlow<Map<String, ModelPackDownloadSnapshot>>(emptyMap())
    val transferMetrics: StateFlow<Map<String, ModelPackDownloadSnapshot>> = _transferMetrics.asStateFlow()

    private val _allowCellularDownload = MutableStateFlow(false)
    val allowCellularDownload: StateFlow<Boolean> = _allowCellularDownload.asStateFlow()

    // Lock ordering invariant: `jobsLock` is strictly a leaf lock (O(1) in-memory state + metrics only;
    // never invokes `stateSink`, disk I/O, or network I/O), so acquiring `jobsLock` inside `sinkLock` is deadlock-free.
    private val sinkLock = Any()
    private val jobsLock = Any()

    private val activeJobs = mutableMapOf<String, Job>()
    private val transferTokens = mutableMapOf<String, Long>()
    private val activeConnections = mutableMapOf<String, HttpURLConnection>()
    private val pausedPacks = mutableSetOf<String>()
    private val removedPacks = mutableSetOf<String>()
    private var nextTransferToken = 0L

    private val shuttingDown = AtomicBoolean(false)
    private val disconnectScope = CoroutineScope(SupervisorJob() + ioDispatcher)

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
        modelPacks: ModelPacksModule,
        freeStorageBytes: Long,
        allowCellularDownload: Boolean = _allowCellularDownload.value,
    ): Job =
        startOrResume(
            descriptor = descriptor,
            stateSink = ModelPacksModuleStateSink(modelPacks),
            freeStorageBytes = freeStorageBytes,
            allowCellularDownload = allowCellularDownload,
        )

    fun startOrResume(
        descriptor: ModelPackDescriptor,
        stateSink: ModelPackTransferStateSink,
        freeStorageBytes: Long,
        allowCellularDownload: Boolean = _allowCellularDownload.value,
    ): Job {
        val packId = descriptor.id
        synchronized(jobsLock) {
            val existingJob = activeJobs[packId]
            if (existingJob != null &&
                existingJob.isActive &&
                packId !in pausedPacks &&
                packId !in removedPacks
            ) {
                return existingJob
            }
        }

        val resolvedUrl = descriptor.resolveDownloadUrl(mirrorBaseUrl)
        if (resolvedUrl == null || !isHttpOrHttpsUrl(resolvedUrl)) {
            val notice =
                if (resolvedUrl == null) {
                    descriptor.customMirrorNoticeVi
                        ?: "Gói model này cần máy chủ mirror nội bộ để tải về."
                } else {
                    "URL tải gói model không hợp lệ — chỉ hỗ trợ HTTP/HTTPS."
                }
            synchronized(sinkLock) {
                stateSink.failModelPackDownload(packId, notice)
                setIdleErrorMetricsIfNoActiveTransfer(
                    packId = packId,
                    downloadedBytes = existingPartLength(descriptor),
                    totalBytes = descriptor.sizeBytes,
                    errorMessage = notice,
                )
            }
            return completedJob()
        }

        val networkPolicy =
            NetworkPolicy(
                isOnWifi = connectivityChecker.isOnWifi(),
                allowCellularDownload = allowCellularDownload,
            )
        val startResult =
            synchronized(sinkLock) {
                stateSink.startModelPackDownload(
                    packId = packId,
                    freeStorageBytes = freeStorageBytes,
                    networkPolicy = networkPolicy,
                )
            }
        when (startResult) {
            is ModelPackMutationOutcome.Failed -> {
                val message = describeCoreErrorVi(startResult.error)
                setIdleErrorMetricsIfNoActiveTransfer(
                    packId = packId,
                    downloadedBytes = existingPartLength(descriptor),
                    totalBytes = descriptor.sizeBytes,
                    errorMessage = message,
                )
                return completedJob()
            }
            is ModelPackMutationOutcome.Succeeded -> {
                if (startResult.pack.status == ModelPackStatus.INSTALLED && installedModelFile(descriptor) != null) {
                    synchronized(jobsLock) {
                        clearMetricsLocked(packId)
                    }
                    return completedJob()
                }
            }
        }

        var priorJob: Job? = null
        var priorConnection: HttpURLConnection? = null
        val job: Job
        synchronized(jobsLock) {
            val existingJob = activeJobs[packId]
            if (existingJob != null &&
                existingJob.isActive &&
                packId !in pausedPacks &&
                packId !in removedPacks
            ) {
                return existingJob
            }
            priorJob = existingJob
            priorConnection = activeConnections.remove(packId)
            pausedPacks.remove(packId)
            removedPacks.remove(packId)
            shuttingDown.set(false)

            val myToken = ++nextTransferToken
            transferTokens[packId] = myToken
            val previousJobToDrain = priorJob
            job =
                scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                    runTransferWithPriorDrain(
                        descriptor = descriptor,
                        initialUrl = resolvedUrl,
                        stateSink = stateSink,
                        transferToken = myToken,
                        priorJob = previousJobToDrain,
                    )
                }
            activeJobs[packId] = job
        }

        priorJob?.cancel()
        disconnectAsync(priorConnection)
        job.invokeOnCompletion {
            synchronized(jobsLock) {
                if (activeJobs[packId] === job) {
                    activeJobs.remove(packId)
                }
            }
        }
        job.start()
        return job
    }

    fun pause(
        packId: String,
        modelPacks: ModelPacksModule,
    ) {
        pause(packId = packId, stateSink = ModelPacksModuleStateSink(modelPacks))
    }

    fun pause(
        packId: String,
        stateSink: ModelPackTransferStateSink,
    ) {
        val jobToCancel: Job?
        val connectionToDisconnect: HttpURLConnection?
        val hadActiveJob: Boolean
        synchronized(jobsLock) {
            pausedPacks.add(packId)
            jobToCancel = activeJobs[packId]
            hadActiveJob = jobToCancel?.isActive == true
            connectionToDisconnect = activeConnections.remove(packId)
        }
        jobToCancel?.cancel()
        disconnectAsync(connectionToDisconnect)

        if (!hadActiveJob) {
            synchronized(sinkLock) {
                val shouldApplyPause =
                    synchronized(jobsLock) {
                        packId in pausedPacks && packId !in removedPacks && !shuttingDown.get()
                    }
                if (shouldApplyPause) {
                    stateSink.pauseModelPackDownload(packId)
                    synchronized(jobsLock) {
                        _transferMetrics.update { current ->
                            val prev = current[packId] ?: return@update current
                            current +
                                (
                                    packId to
                                        prev.copy(
                                            bytesPerSecond = 0L,
                                            isVerifying = false,
                                            errorMessage = null,
                                        )
                                )
                        }
                    }
                }
            }
        }
    }

    fun removePack(
        descriptor: ModelPackDescriptor,
        modelPacks: ModelPacksModule,
    ) {
        removePack(descriptor = descriptor, stateSink = ModelPacksModuleStateSink(modelPacks))
    }

    fun removePack(
        descriptor: ModelPackDescriptor,
        stateSink: ModelPackTransferStateSink,
    ) {
        val packId = descriptor.id
        val jobToCancel: Job?
        val connectionToDisconnect: HttpURLConnection?
        synchronized(jobsLock) {
            removedPacks.add(packId)
            pausedPacks.remove(packId)
            transferTokens.remove(packId)
            jobToCancel = activeJobs[packId]
            connectionToDisconnect = activeConnections.remove(packId)
            clearMetricsLocked(packId)
        }
        jobToCancel?.cancel()
        disconnectAsync(connectionToDisconnect)

        synchronized(sinkLock) {
            deletePackFiles(descriptor)
            synchronized(jobsLock) {
                clearMetricsLocked(packId)
            }
            stateSink.removeModelPack(packId)
        }
    }

    fun cancelAll() {
        shuttingDown.set(true)
        val jobs: List<Job>
        val connections: List<HttpURLConnection>
        synchronized(jobsLock) {
            transferTokens.clear()
            jobs = activeJobs.values.toList()
            activeJobs.clear()
            connections = activeConnections.values.toList()
            activeConnections.clear()
        }
        disconnectAllAsync(connections)
        jobs.forEach { it.cancel() }
    }

    private suspend fun runTransferWithPriorDrain(
        descriptor: ModelPackDescriptor,
        initialUrl: String,
        stateSink: ModelPackTransferStateSink,
        transferToken: Long,
        priorJob: Job?,
    ) {
        if (priorJob != null) {
            priorJob.cancel()
            withContext(NonCancellable) {
                priorJob.join()
            }
        }
        val packId = descriptor.id
        if (!isCurrentToken(packId, transferToken)) {
            return
        }
        if (isPaused(packId) || !coroutineContext.isActive) {
            handleStopOrRemoval(
                descriptor = descriptor,
                partFile = partFile(descriptor),
                stateSink = stateSink,
                transferToken = transferToken,
            )
            return
        }
        executeTransfer(
            descriptor = descriptor,
            initialUrl = initialUrl,
            stateSink = stateSink,
            transferToken = transferToken,
        )
    }

    private suspend fun executeTransfer(
        descriptor: ModelPackDescriptor,
        initialUrl: String,
        stateSink: ModelPackTransferStateSink,
        transferToken: Long,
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
            setMetricsIfCurrent(
                packId = packId,
                transferToken = transferToken,
                snapshot =
                    ModelPackDownloadSnapshot(
                        packId = packId,
                        downloadedBytes = initialOffset,
                        totalBytes = descriptor.sizeBytes,
                        bytesPerSecond = 0L,
                        isVerifying = false,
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
                val opened =
                    openWithRedirects(
                        initialUrl = initialUrl,
                        rangeOffset = initialOffset,
                        packId = packId,
                        transferToken = transferToken,
                    )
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
                                transferToken = transferToken,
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
                                transferToken = transferToken,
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
                        recordFailure(descriptor, tempPartFile, errMsg, stateSink, transferToken)
                        return
                    }
                }
            }

            if (!isCurrentToken(packId, transferToken)) {
                cleanupFilesIfRemoved(descriptor)
                return
            }
            if (isPaused(packId) || !coroutineContext.isActive) {
                recordPause(descriptor, tempPartFile, effectiveTotal, stateSink, transferToken)
                return
            }
            if (effectiveTotal > 0L && downloaded < effectiveTotal) {
                throw IOException("Kết nối kết thúc sớm ($downloaded/$effectiveTotal byte)")
            }

            // Verification phase
            setMetricsIfCurrent(
                packId = packId,
                transferToken = transferToken,
                snapshot =
                    ModelPackDownloadSnapshot(
                        packId = packId,
                        downloadedBytes = downloaded,
                        totalBytes = effectiveTotal,
                        bytesPerSecond = 0L,
                        isVerifying = true,
                        errorMessage = null,
                    ),
            )

            val actualSha256 = computeSha256Hex(tempPartFile)
            if (!isCurrentToken(packId, transferToken)) {
                cleanupFilesIfRemoved(descriptor)
                return
            }
            if (isPaused(packId) || !coroutineContext.isActive) {
                recordPause(descriptor, tempPartFile, effectiveTotal, stateSink, transferToken)
                return
            }

            if (actualSha256.equals(descriptor.checksumSha256.trim(), ignoreCase = true)) {
                val targetFile = File(storageDir, descriptor.localFileName)
                synchronized(sinkLock) {
                    if (!isCurrentToken(packId, transferToken) || isPaused(packId) || shuttingDown.get()) {
                        cleanupFilesIfRemovedLocked(descriptor)
                        return
                    }
                    atomicMoveReplacing(source = tempPartFile, target = targetFile)
                    stateSink.completeModelPackDownload(packId, actualSha256)
                    synchronized(jobsLock) {
                        if (transferTokens[packId] == transferToken) {
                            clearMetricsLocked(packId)
                        }
                    }
                }
            } else {
                val mismatchMsg = "Tệp tải về bị lỗi kiểm tra SHA-256 — nhấn thử lại."
                synchronized(sinkLock) {
                    if (!isCurrentToken(packId, transferToken) || shuttingDown.get()) {
                        cleanupFilesIfRemovedLocked(descriptor)
                        return
                    }
                    tempPartFile.delete()
                    stateSink.updateModelPackProgress(packId, 0L)
                    stateSink.failModelPackDownload(packId, mismatchMsg)
                    setMetricsIfCurrent(
                        packId = packId,
                        transferToken = transferToken,
                        snapshot =
                            ModelPackDownloadSnapshot(
                                packId = packId,
                                downloadedBytes = 0L,
                                totalBytes = descriptor.sizeBytes,
                                bytesPerSecond = 0L,
                                isVerifying = false,
                                errorMessage = mismatchMsg,
                            ),
                    )
                }
            }
        } catch (_: CancellationException) {
            handleStopOrRemoval(descriptor, tempPartFile, stateSink, transferToken)
        } catch (ex: IOException) {
            if (shuttingDown.get() ||
                !isCurrentToken(packId, transferToken) ||
                isPaused(packId) ||
                !coroutineContext.isActive
            ) {
                handleStopOrRemoval(descriptor, tempPartFile, stateSink, transferToken)
            } else {
                val reason = "Mất kết nối khi tải (${ex.message ?: "lỗi mạng"}) — nhấn tiếp tục tải."
                recordFailure(descriptor, tempPartFile, reason, stateSink, transferToken)
            }
        } catch (ex: Exception) {
            if (shuttingDown.get() ||
                !isCurrentToken(packId, transferToken) ||
                isPaused(packId) ||
                !coroutineContext.isActive
            ) {
                handleStopOrRemoval(descriptor, tempPartFile, stateSink, transferToken)
            } else {
                val reason = "Lỗi tải gói (${ex.message ?: "không xác định"}) — nhấn thử lại."
                recordFailure(descriptor, tempPartFile, reason, stateSink, transferToken)
            }
        } finally {
            connection?.let { conn ->
                synchronized(jobsLock) {
                    if (activeConnections[packId] === conn) {
                        activeConnections.remove(packId)
                    }
                }
                runCatching { conn.disconnect() }
            }
            cleanupFilesIfRemoved(descriptor)
        }
    }

    private fun openWithRedirects(
        initialUrl: String,
        rangeOffset: Long,
        packId: String,
        transferToken: Long,
    ): HttpURLConnection {
        var currentUrl = initialUrl
        for (hop in 0..MAX_REDIRECTS) {
            val currentUri = validateHttpUri(currentUrl)
            val connection =
                (currentUri.toURL().openConnection() as? HttpURLConnection)
                    ?: throw IOException("Không thể mở kết nối HTTP cho $currentUrl")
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

            val registered =
                synchronized(jobsLock) {
                    if (transferTokens[packId] == transferToken &&
                        packId !in pausedPacks &&
                        packId !in removedPacks &&
                        !shuttingDown.get()
                    ) {
                        activeConnections[packId] = connection
                        true
                    } else {
                        false
                    }
                }
            if (!registered) {
                runCatching { connection.disconnect() }
                throw CancellationException("Transfer superseded or stopped before connect")
            }

            val code = connection.responseCode
            if (code in REDIRECT_STATUS_CODES) {
                val location = connection.getHeaderField("Location")?.trim()
                synchronized(jobsLock) {
                    if (activeConnections[packId] === connection) {
                        activeConnections.remove(packId)
                    }
                }
                connection.disconnect()
                if (location.isNullOrEmpty()) {
                    throw IOException("Phản hồi chuyển hướng HTTP $code thiếu Location header")
                }
                if (hop == MAX_REDIRECTS) {
                    throw IOException("Quá số lần chuyển hướng tối đa ($MAX_REDIRECTS)")
                }
                val resolvedUri =
                    try {
                        currentUri.resolve(location)
                    } catch (ex: Exception) {
                        throw IOException("URL chuyển hướng không hợp lệ ($location)", ex)
                    }
                validateHttpUri(resolvedUri.toString())
                currentUrl = resolvedUri.toString()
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
        transferToken: Long,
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

                while (coroutineContext.isActive && isActiveTransfer(packId, transferToken)) {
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
                        setMetricsIfCurrent(
                            packId = packId,
                            transferToken = transferToken,
                            snapshot =
                                ModelPackDownloadSnapshot(
                                    packId = packId,
                                    downloadedBytes = downloaded,
                                    totalBytes = totalBytes,
                                    bytesPerSecond = smoothedBps,
                                    isVerifying = false,
                                    errorMessage = null,
                                ),
                        )
                        synchronized(sinkLock) {
                            if (isActiveTransfer(packId, transferToken) && !shuttingDown.get()) {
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

        if (isActiveTransfer(packId, transferToken) && coroutineContext.isActive) {
            synchronized(sinkLock) {
                if (isActiveTransfer(packId, transferToken) && !shuttingDown.get()) {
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

        // API 24-25 fallback: POSIX renameTo overwrites target without pre-deleting; use backup recovery if rename fails.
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

    private fun handleStopOrRemoval(
        descriptor: ModelPackDescriptor,
        partFile: File,
        stateSink: ModelPackTransferStateSink,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get()) return
        if (!isCurrentToken(packId, transferToken)) {
            cleanupFilesIfRemoved(descriptor)
            return
        }
        if (isPaused(packId)) {
            recordPause(descriptor, partFile, descriptor.sizeBytes, stateSink, transferToken)
        }
    }

    private fun recordPause(
        descriptor: ModelPackDescriptor,
        partFile: File,
        totalBytes: Long,
        stateSink: ModelPackTransferStateSink,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get() || !isCurrentToken(packId, transferToken)) return
        val savedBytes = if (partFile.isFile) partFile.length().coerceIn(0L, descriptor.sizeBytes) else 0L
        synchronized(sinkLock) {
            if (!isCurrentToken(packId, transferToken) || shuttingDown.get()) return
            stateSink.updateModelPackProgress(packId, savedBytes)
            stateSink.pauseModelPackDownload(packId)
            setMetricsIfCurrent(
                packId = packId,
                transferToken = transferToken,
                snapshot =
                    ModelPackDownloadSnapshot(
                        packId = packId,
                        downloadedBytes = savedBytes,
                        totalBytes = totalBytes.takeIf { it > 0L } ?: descriptor.sizeBytes,
                        bytesPerSecond = 0L,
                        isVerifying = false,
                        errorMessage = null,
                    ),
            )
        }
    }

    private fun recordFailure(
        descriptor: ModelPackDescriptor,
        partFile: File,
        reason: String,
        stateSink: ModelPackTransferStateSink,
        transferToken: Long,
    ) {
        val packId = descriptor.id
        if (shuttingDown.get() || !isCurrentToken(packId, transferToken)) return
        val savedBytes = if (partFile.isFile) partFile.length().coerceIn(0L, descriptor.sizeBytes) else 0L
        synchronized(sinkLock) {
            if (!isCurrentToken(packId, transferToken) || shuttingDown.get()) return
            if (savedBytes > 0L) {
                stateSink.updateModelPackProgress(packId, savedBytes)
            }
            stateSink.failModelPackDownload(packId, reason)
            setMetricsIfCurrent(
                packId = packId,
                transferToken = transferToken,
                snapshot =
                    ModelPackDownloadSnapshot(
                        packId = packId,
                        downloadedBytes = savedBytes,
                        totalBytes = descriptor.sizeBytes,
                        bytesPerSecond = 0L,
                        isVerifying = false,
                        errorMessage = reason,
                    ),
            )
        }
    }

    private fun disconnectAsync(connection: HttpURLConnection?) {
        if (connection == null) return
        disconnectScope.launch {
            runCatching { connection.disconnect() }
        }
    }

    private fun disconnectAllAsync(connections: List<HttpURLConnection>) {
        if (connections.isEmpty()) return
        disconnectScope.launch {
            connections.forEach { conn -> runCatching { conn.disconnect() } }
        }
    }

    private fun isCurrentToken(
        packId: String,
        transferToken: Long,
    ): Boolean =
        synchronized(jobsLock) {
            transferTokens[packId] == transferToken && packId !in removedPacks
        }

    private fun isActiveTransfer(
        packId: String,
        transferToken: Long,
    ): Boolean =
        synchronized(jobsLock) {
            transferTokens[packId] == transferToken &&
                packId !in pausedPacks &&
                packId !in removedPacks &&
                !shuttingDown.get()
        }

    private fun isPaused(packId: String): Boolean =
        synchronized(jobsLock) {
            packId in pausedPacks
        }

    private fun cleanupFilesIfRemoved(descriptor: ModelPackDescriptor) {
        synchronized(sinkLock) {
            cleanupFilesIfRemovedLocked(descriptor)
        }
    }

    private fun cleanupFilesIfRemovedLocked(descriptor: ModelPackDescriptor) {
        val removed = synchronized(jobsLock) { descriptor.id in removedPacks }
        if (removed) {
            deletePackFiles(descriptor)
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

    private fun setMetricsIfCurrent(
        packId: String,
        transferToken: Long,
        snapshot: ModelPackDownloadSnapshot,
    ) {
        synchronized(jobsLock) {
            if (transferTokens[packId] != transferToken || packId in removedPacks || shuttingDown.get()) {
                return
            }
            _transferMetrics.update { current -> current + (packId to snapshot) }
        }
    }

    private fun setIdleErrorMetricsIfNoActiveTransfer(
        packId: String,
        downloadedBytes: Long,
        totalBytes: Long,
        errorMessage: String,
    ) {
        synchronized(jobsLock) {
            val active = activeJobs[packId]
            if (active != null && active.isActive && packId !in pausedPacks && packId !in removedPacks) {
                return
            }
            _transferMetrics.update { current ->
                current +
                    (
                        packId to
                            ModelPackDownloadSnapshot(
                                packId = packId,
                                downloadedBytes = downloadedBytes,
                                totalBytes = totalBytes,
                                bytesPerSecond = 0L,
                                isVerifying = false,
                                errorMessage = errorMessage,
                            )
                    )
            }
        }
    }

    private fun clearMetricsLocked(packId: String) {
        _transferMetrics.update { current -> current - packId }
    }

    private fun completedJob(): Job = Job().apply { complete() }

    private fun isJavaNioMoveAvailable(): Boolean =
        Build.VERSION.SDK_INT == 0 || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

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

        private fun isHttpOrHttpsUrl(rawUrl: String): Boolean =
            try {
                val scheme = URI(rawUrl).scheme?.lowercase(Locale.US)
                scheme == "http" || scheme == "https"
            } catch (_: Exception) {
                false
            }

        private fun validateHttpUri(rawUrl: String): URI {
            val uri =
                try {
                    URI(rawUrl)
                } catch (ex: Exception) {
                    throw IOException("URL tải xuống không hợp lệ ($rawUrl)", ex)
                }
            val scheme = uri.scheme?.lowercase(Locale.US)
            if (scheme != "http" && scheme != "https") {
                throw IOException("Chuyển hướng sang giao thức không hợp lệ (${uri.scheme ?: "none"})")
            }
            return uri
        }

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
