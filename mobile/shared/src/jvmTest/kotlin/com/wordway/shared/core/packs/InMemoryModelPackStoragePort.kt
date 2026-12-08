package com.wordway.shared.core.packs

import com.wordway.shared.core.speech.OnnxSpeechPackManifest
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

internal open class InMemoryModelPackStoragePort(
    var freeBytes: Long = 10L * 1024L * 1024L * 1024L,
) : ModelPackStoragePort {
    val installedFiles = mutableMapOf<String, ByteArray>()
    val installedDirectories = mutableMapOf<String, Map<String, ByteArray>>()
    val partFiles = mutableMapOf<String, ByteArray>()
    val stagedFiles = mutableMapOf<String, MutableMap<String, ByteArray>>()

    override fun freeStorageBytes(): Long = freeBytes

    override fun scanFiles(descriptors: List<ModelPackDescriptor>): ModelPackDiskScan {
        val installedIds = mutableSetOf<String>()
        val partials = mutableMapOf<String, Long>()
        for (desc in descriptors) {
            val isInstalled =
                when (desc.archiveFormat) {
                    ModelPackArchiveFormat.SINGLE_FILE ->
                        installedFiles[desc.localFileName]?.isNotEmpty() == true
                    ModelPackArchiveFormat.ZIP_ARCHIVE,
                    ModelPackArchiveFormat.MULTI_FILE_MANIFEST,
                    ->
                        installedDirectories[desc.localFileName]?.containsKey(VERIFIED_ARCHIVE_MARKER_FILE) == true
                }
            if (isInstalled) {
                installedIds.add(desc.id)
            } else if (desc.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
                val stagedBytes = stagedFiles[desc.localFileName]?.values?.sumOf { it.size.toLong() } ?: 0L
                if (stagedBytes > 0L) {
                    partials[desc.id] = stagedBytes
                }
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
        if (descriptor.archiveFormat == ModelPackArchiveFormat.MULTI_FILE_MANIFEST) {
            stagedFiles[descriptor.localFileName]?.values?.sumOf { it.size.toLong() } ?: 0L
        } else {
            partFiles[descriptor.localFileName]?.size?.toLong() ?: 0L
        }

    override fun installedFilePath(descriptor: ModelPackDescriptor): String? =
        if (descriptor.archiveFormat == ModelPackArchiveFormat.SINGLE_FILE &&
            installedFiles[descriptor.localFileName]?.isNotEmpty() == true
        ) {
            "/virtual/model_packs/${descriptor.localFileName}"
        } else {
            null
        }

    override fun installedDirectoryPath(descriptor: ModelPackDescriptor): String? =
        if (descriptor.isDirectoryPack &&
            installedDirectories[descriptor.localFileName]?.containsKey(VERIFIED_ARCHIVE_MARKER_FILE) == true
        ) {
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
        if (!fromPartFile && descriptor.isDirectoryPack) {
            return installedDirectories[descriptor.localFileName]
                ?.get(VERIFIED_ARCHIVE_MARKER_FILE)
                ?.decodeToString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        }
        val data =
            if (fromPartFile) {
                partFiles[descriptor.localFileName]
            } else {
                installedFiles[descriptor.localFileName]
            } ?: return null
        return sha256Hex(data)
    }

    override fun atomicCommitPart(descriptor: ModelPackDescriptor): String {
        val part =
            requireNotNull(partFiles[descriptor.localFileName]) {
                "Missing part file for ${descriptor.localFileName}"
            }
        return when (descriptor.archiveFormat) {
            ModelPackArchiveFormat.SINGLE_FILE -> {
                installedFiles[descriptor.localFileName] = part
                partFiles.remove(descriptor.localFileName)
                "/virtual/model_packs/${descriptor.localFileName}"
            }
            ModelPackArchiveFormat.ZIP_ARCHIVE -> {
                val extracted = extractZipSafely(part)
                extracted[VERIFIED_ARCHIVE_MARKER_FILE] = sha256Hex(part).encodeToByteArray()
                installedDirectories[descriptor.localFileName] = extracted.toMap()
                partFiles.remove(descriptor.localFileName)
                "/virtual/model_packs/${descriptor.localFileName}"
            }
            ModelPackArchiveFormat.MULTI_FILE_MANIFEST ->
                throw UnsupportedOperationException(
                    "Use atomicCommitStagedDirectory for MULTI_FILE_MANIFEST packs",
                )
        }
    }

    override fun stagedFileSize(
        descriptor: ModelPackDescriptor,
        relativePath: String,
    ): Long = stagedFiles[descriptor.localFileName]?.get(relativePath)?.size?.toLong() ?: 0L

    override fun openStagedFileWriter(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        startOffset: Long,
    ): PartFileWriter {
        val safePath =
            requireNotNull(
                OnnxSpeechPackManifest.normalizeRelativePath(
                    relativePath,
                    requireOnnxExtension = false,
                ),
            ) {
                "Unsafe staged file relative path: $relativePath"
            }
        val packStage = stagedFiles.getOrPut(descriptor.localFileName) { mutableMapOf() }
        val existing = packStage[safePath] ?: ByteArray(0)
        val prefixLen = startOffset.toInt().coerceIn(0, existing.size)
        val out = ByteArrayOutputStream()
        if (prefixLen > 0) {
            out.write(existing, 0, prefixLen)
        }
        packStage[safePath] = out.toByteArray()
        return object : PartFileWriter {
            override fun write(
                bytes: ByteArray,
                offset: Int,
                length: Int,
            ) {
                out.write(bytes, offset, length)
                packStage[safePath] = out.toByteArray()
            }

            override fun sync() {
                packStage[safePath] = out.toByteArray()
            }

            override fun close() {
                packStage[safePath] = out.toByteArray()
            }
        }
    }

    override fun computeStagedFileSha256Hex(
        descriptor: ModelPackDescriptor,
        relativePath: String,
        cancellation: TransferCancellationToken,
    ): String? {
        if (cancellation.isCancelled) return null
        val data = stagedFiles[descriptor.localFileName]?.get(relativePath) ?: return null
        return sha256Hex(data)
    }

    override fun atomicCommitStagedDirectory(
        descriptor: ModelPackDescriptor,
        manifestJson: String,
        verifiedBundleSha256: String,
    ): String {
        val staged =
            requireNotNull(stagedFiles[descriptor.localFileName]?.takeIf { it.isNotEmpty() }) {
                "Missing staged files for ${descriptor.localFileName}"
            }
        val committed = linkedMapOf<String, ByteArray>()
        for ((path, bytes) in staged) {
            committed[path] = bytes.copyOf()
        }
        if (manifestJson.isNotBlank()) {
            committed[OnnxSpeechPackManifest.MANIFEST_FILE_NAME] = manifestJson.encodeToByteArray()
        }
        committed[VERIFIED_ARCHIVE_MARKER_FILE] = verifiedBundleSha256.trim().lowercase().encodeToByteArray()
        installedDirectories[descriptor.localFileName] = committed.toMap()
        stagedFiles.remove(descriptor.localFileName)
        return "/virtual/model_packs/${descriptor.localFileName}"
    }

    override fun deletePackFiles(
        descriptor: ModelPackDescriptor,
        deleteInstalled: Boolean,
        deletePart: Boolean,
    ) {
        if (deleteInstalled) {
            installedFiles.remove(descriptor.localFileName)
            installedDirectories.remove(descriptor.localFileName)
        }
        if (deletePart) {
            partFiles.remove(descriptor.localFileName)
            stagedFiles.remove(descriptor.localFileName)
        }
    }

    private fun extractZipSafely(archiveBytes: ByteArray): MutableMap<String, ByteArray> {
        if (archiveBytes.size < 4 ||
            archiveBytes[0] != 'P'.code.toByte() ||
            archiveBytes[1] != 'K'.code.toByte()
        ) {
            throw IllegalArgumentException("Corrupt ZIP archive header")
        }
        val staged = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(archiveBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val rawName = entry.name
                val normalized = rawName.replace('\\', '/')
                if (normalized.isBlank() ||
                    normalized.startsWith("/") ||
                    normalized.contains(":") ||
                    normalized.split('/').any { segment -> segment == ".." }
                ) {
                    throw IllegalArgumentException("Zip-slip entry rejected: $rawName")
                }
                if (!entry.isDirectory) {
                    staged[normalized] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        if (staged.isEmpty()) {
            throw IllegalArgumentException("ZIP archive contained no extractable files")
        }
        return staged
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { b -> "%02x".format(Locale.US, b) }
}
