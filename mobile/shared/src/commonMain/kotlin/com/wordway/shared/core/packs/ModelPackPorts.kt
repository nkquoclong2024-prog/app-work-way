package com.wordway.shared.core.packs

import com.wordway.shared.core.ask.SessionLock

/**
 * Cooperative cancellation token with off-thread abort hooks (`HttpURLConnection.disconnect()` on
 * Android, `URLSessionTask.cancel()` on iOS) so pausing, removing, or closing immediately aborts
 * blocked OS socket reads without waiting for read timeouts.
 */
class TransferCancellationToken {
    private val lock = SessionLock()
    private var cancelled: Boolean = false
    private val hooks = mutableMapOf<Long, () -> Unit>()
    private var nextHookId: Long = 0L

    val isCancelled: Boolean
        get() = lock.withLock { cancelled }

    /**
     * Registers an abort callback invoked immediately if already cancelled, or synchronously when
     * [cancel] fires. Returns an unregister closure safe to invoke from `finally` blocks.
     */
    fun onCancel(hook: () -> Unit): () -> Unit {
        val hookId =
            lock.withLock {
                if (cancelled) {
                    null
                } else {
                    val id = ++nextHookId
                    hooks[id] = hook
                    id
                }
            }
        if (hookId == null) {
            runCatching { hook() }
            return {}
        }
        return {
            lock.withLock {
                hooks.remove(hookId)
            }
        }
    }

    fun cancel() {
        val toInvoke =
            lock.withLock {
                if (cancelled) {
                    emptyList()
                } else {
                    cancelled = true
                    val copy = hooks.values.toList()
                    hooks.clear()
                    copy
                }
            }
        toInvoke.forEach { hook ->
            runCatching { hook() }
        }
    }
}

data class SingleHopRequest(
    val url: String,
    val rangeHeader: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
) {
    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 15_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
    }
}

data class SingleHopHeaders(
    val statusCode: Int,
    val location: String? = null,
    val contentRange: String? = null,
    val contentLength: Long? = null,
)

sealed interface SingleHopOutcome {
    data class Completed(
        val headers: SingleHopHeaders,
        val bytesStreamed: Long,
    ) : SingleHopOutcome

    data object Cancelled : SingleHopOutcome

    data class TransportError(
        val message: String,
    ) : SingleHopOutcome
}

/**
 * Narrow OS HTTP I/O seam behind ADR-0008.
 *
 * Implementations MUST disable automatic redirect following (`instanceFollowRedirects = false` on
 * Android, `completionHandler(nil)` in `willPerformHTTPRedirection` on iOS) so KMP [ModelPacksModule]
 * owns scheme validation, the 8-hop cap, RFC 3986 relative `Location` resolution, `Range` header
 * preservation, and `200`/`206`/`416` semantics uniformly across platforms.
 */
interface ModelPackTransferPort {
    fun isOnWifi(): Boolean

    /**
     * Executes a single HTTP GET hop without following redirects.
     *
     * Invokes [onHeaders] when HTTP response headers arrive. Streams the response body via
     * [onChunk] if and only if [onHeaders] returns `true`.
     */
    suspend fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome
}

data class ModelPackDiskScan(
    val installedPackIds: Set<String> = emptySet(),
    val partialBytesByPackId: Map<String, Long> = emptyMap(),
)

interface PartFileWriter : AutoCloseable {
    fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    )

    fun sync()

    override fun close()
}

/**
 * Marker file written inside an installed directory [ModelPackDescriptor] (`ZIP_ARCHIVE` or
 * `MULTI_FILE_MANIFEST`) after SHA-256 verification and atomic commit. Contains the lowercase
 * 64-character hex SHA-256 digest of the verified bundle so startup reconciliation can validate
 * installed directories without attempting to hash a directory handle.
 */
const val VERIFIED_ARCHIVE_MARKER_FILE: String = ".wordway-verified-sha256"

/**
 * Narrow OS filesystem & hardware SHA-256 seam behind ADR-0008, ADR-0010, and ADR-0011.
 */
interface ModelPackStoragePort {
    fun freeStorageBytes(): Long

    fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan

    fun partFileSize(descriptor: ModelPackDescriptor): Long

    fun installedFilePath(descriptor: ModelPackDescriptor): String?

    /**
     * Returns the absolute path to the verified installed directory for a `ZIP_ARCHIVE` or
     * `MULTI_FILE_MANIFEST` pack, or `null` when not installed or for a `SINGLE_FILE` pack.
     */
    fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? = null

    fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter

    /**
     * Streams SHA-256 natively (`MessageDigest` on JVM/Android, `CryptoKit.SHA256` on iOS) so zero
     * model bytes cross the Kotlin/Swift boundary during verification. Returns lowercase 64-char hex,
     * or `null` when cancelled or when the target file does not exist.
     *
     * When [fromPartFile] is `false` for a directory pack (`ZIP_ARCHIVE` or `MULTI_FILE_MANIFEST`),
     * reads the verified SHA-256 digest recorded in [VERIFIED_ARCHIVE_MARKER_FILE] inside the
     * installed directory.
     */
    fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean = true,
        cancellation: TransferCancellationToken = TransferCancellationToken(),
    ): String?

    /**
     * Atomically commits `<localFileName>.part`:
     * - For `SINGLE_FILE`: atomically replaces `<localFileName>` with `<localFileName>.part` and
     *   returns the absolute installed file path.
     * - For `ZIP_ARCHIVE`: validates entries against zip-slip traversal, extracts into a staging
     *   directory (`<localFileName>.extracting`), writes [VERIFIED_ARCHIVE_MARKER_FILE], excludes
     *   from OS cloud backup where applicable, atomically moves into `<localFileName>`, deletes
     *   `.part`, and returns the installed directory path (rolling back staging on any failure).
     */
    fun atomicCommitPart(descriptor: ModelPackDescriptor): String

    /**
     * Returns the byte length of a single staged file inside `<localFileName>.staging/<relativePath>`
     * for a `MULTI_FILE_MANIFEST` pack, or `0L` when missing.
     */
    fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long = 0L

    /**
     * Opens a writer for `<localFileName>.staging/<relativePath>` positioned at [startOffset]
     * (creating parent subdirectories safely and rejecting path traversal).
     */
    fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): PartFileWriter =
        throw UnsupportedOperationException(
            "Staged multi-file downloads are not supported by this ModelPackStoragePort",
        )

    /**
     * Computes lowercase 64-char hex SHA-256 natively for `<localFileName>.staging/<relativePath>`,
     * returning `null` when cancelled or when the staged file does not exist.
     */
    fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken = TransferCancellationToken(),
    ): String? = null

    /**
     * Atomically commits `<localFileName>.staging` for a `MULTI_FILE_MANIFEST` pack:
     * writes `manifest.json` (when [manifestJson] is non-blank) and [VERIFIED_ARCHIVE_MARKER_FILE]
     * containing [verifiedBundleSha256], excludes from OS cloud backup where applicable, atomically
     * moves the staging directory into `<localFileName>`, and returns the absolute directory path.
     */
    fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): String =
        throw UnsupportedOperationException(
            "Staged multi-file commit is not supported by this ModelPackStoragePort",
        )

    fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean = true,
        deletePart: Boolean = true,
    )

    companion object {
        const val VERIFIED_ARCHIVE_MARKER_FILE: String =
            com.wordway.shared.core.packs.VERIFIED_ARCHIVE_MARKER_FILE
    }
}

/**
 * Optional OS hardware probe + on-device LiteRT benchmark runner invoked by [ModelPacksModule]
 * both after first core pack install (for automatic low-priority `DeviceTier` calibration) and on
 * explicit learner benchmark requests from Settings.
 */
interface ModelPackBenchmarkPort {
    fun probeDeviceCapabilities(): DeviceCapabilities?

    suspend fun runBenchmark(
        packId: String,
        installedFilePath: String,
        cancellation: TransferCancellationToken,
    ): OfflineBenchmarkMetrics?
}

object NoOpModelPackTransferPort : ModelPackTransferPort {
    override fun isOnWifi(): Boolean = true

    override suspend fun executeSingleHop(
        request: SingleHopRequest,
        cancellation: TransferCancellationToken,
        onHeaders: (SingleHopHeaders) -> Boolean,
        onChunk: (buffer: ByteArray, length: Int) -> Unit,
    ): SingleHopOutcome = SingleHopOutcome.TransportError("ModelPackTransferPort chưa được cấu hình")
}

object NoOpModelPackStoragePort : ModelPackStoragePort {
    override fun freeStorageBytes(): Long = Long.MAX_VALUE

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan = ModelPackDiskScan()

    override fun partFileSize(descriptor: ModelPackDescriptor): Long = 0L

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? = null

    override fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? = null

    override fun openPartWriter(
        descriptor: ModelPackDescriptor,
        startOffset: Long,
    ): PartFileWriter =
        object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) = Unit

            override fun sync() = Unit

            override fun close() = Unit
        }

    override fun computeSha256Hex(
        descriptor: ModelPackDescriptor,
        fromPartFile: Boolean,
        cancellation: TransferCancellationToken,
    ): String? = null

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String = descriptor.localFileName

    override fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long = 0L

    override fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): PartFileWriter =
        object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) = Unit

            override fun sync() = Unit

            override fun close() = Unit
        }

    override fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken,
    ): String? = null

    override fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): String = descriptor.localFileName

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) = Unit
}
