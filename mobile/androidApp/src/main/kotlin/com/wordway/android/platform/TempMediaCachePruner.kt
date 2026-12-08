package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import java.net.URI

internal data class ExifTransform(
    val rotationDegrees: Float,
    val mirrorHorizontal: Boolean,
)

/**
 * Pure Kotlin EXIF orientation mapping (`ExifInterface.ORIENTATION_*` integer tags 1..8)
 * shared across photo compression, object cropping, and Moments privacy blur.
 */
internal object ExifOrientationPolicy {
    fun transformFor(orientation: Int): ExifTransform =
        when (orientation) {
            2 -> ExifTransform(rotationDegrees = 0f, mirrorHorizontal = true)
            3 -> ExifTransform(rotationDegrees = 180f, mirrorHorizontal = false)
            4 -> ExifTransform(rotationDegrees = 180f, mirrorHorizontal = true)
            5 -> ExifTransform(rotationDegrees = 90f, mirrorHorizontal = true)
            6 -> ExifTransform(rotationDegrees = 90f, mirrorHorizontal = false)
            7 -> ExifTransform(rotationDegrees = 270f, mirrorHorizontal = true)
            8 -> ExifTransform(rotationDegrees = 270f, mirrorHorizontal = false)
            else -> ExifTransform(rotationDegrees = 0f, mirrorHorizontal = false)
        }
}

/**
 * Bounded TTL + max-file-count cache pruner for temporary media captures, privacy-blurred uploads,
 * voice recordings, and orphaned local object crops/stickers.
 */
internal object TempMediaCachePruner {
    const val DEFAULT_MAX_FILES = 20
    const val DEFAULT_MAX_AGE_MS = 24L * 60L * 60L * 1000L

    fun pruneDirectory(
        directory: File,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
        nowMs: Long = System.currentTimeMillis(),
        prefixFilter: String? = null,
        protectedPaths: Set<String> = emptySet(),
    ): Int {
        if (!directory.isDirectory) return 0
        val safeMaxFiles = maxFiles.coerceAtLeast(0)
        val safeMaxAgeMs = maxAgeMs.coerceAtLeast(0L)
        val normalizedProtected =
            protectedPaths
                .mapNotNull { path -> runCatching { File(path).canonicalPath }.getOrNull() }
                .toSet()

        val candidates =
            directory
                .listFiles()
                ?.filter { file ->
                    file.isFile &&
                        (prefixFilter == null || file.name.startsWith(prefixFilter))
                }.orEmpty()

        var deletedCount = 0
        val survivors = mutableListOf<File>()

        for (file in candidates) {
            val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
            if (canonical in normalizedProtected) {
                survivors.add(file)
                continue
            }
            val ageMs = (nowMs - file.lastModified()).coerceAtLeast(0L)
            if (ageMs > safeMaxAgeMs) {
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    deletedCount += 1
                }
            } else {
                survivors.add(file)
            }
        }

        if (survivors.size > safeMaxFiles) {
            val orderedNewestFirst = survivors.sortedByDescending { it.lastModified() }
            for (index in safeMaxFiles until orderedNewestFirst.size) {
                val excess = orderedNewestFirst[index]
                val canonical = runCatching { excess.canonicalPath }.getOrDefault(excess.absolutePath)
                if (canonical in normalizedProtected) continue
                if (runCatching { excess.delete() }.getOrDefault(false)) {
                    deletedCount += 1
                }
            }
        }

        return deletedCount
    }

    fun resolveLocalFile(uriString: String?): File? {
        val trimmed = uriString?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) return null
        if (trimmed.startsWith("content:", ignoreCase = true) ||
            trimmed.startsWith("http:", ignoreCase = true) ||
            trimmed.startsWith("https:", ignoreCase = true)
        ) {
            return null
        }
        return if (trimmed.startsWith("file:", ignoreCase = true)) {
            runCatching { File(URI(trimmed)) }.getOrNull()
        } else {
            File(trimmed)
        }
    }

    fun canonicalPathsForUris(uris: Collection<String>): Set<String> =
        uris
            .mapNotNull { uri -> resolveLocalFile(uri)?.let { f -> runCatching { f.canonicalPath }.getOrNull() } }
            .toSet()
}

/**
 * OOM-safe two-pass (`inJustDecodeBounds` + `inSampleSize`) bitmap loader with EXIF orientation
 * normalization supporting `content://`, `file://`, and direct filesystem paths.
 */
internal object AndroidBitmapLoader {
    fun decodeDownsampledUpright(
        context: Context,
        sourceUriString: String?,
        maxLongEdgePx: Int,
        preferredConfig: Bitmap.Config? = null,
        sampleSizeCalculator: (width: Int, height: Int) -> Int = { w, h ->
            AndroidPhotoCompressor.computeInSampleSize(w, h, maxLongEdgePx)
        },
    ): Bitmap? {
        val trimmed = sourceUriString?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) return null

        val isContentUri = trimmed.startsWith("content:", ignoreCase = true)
        val contentUri = if (isContentUri) runCatching { Uri.parse(trimmed) }.getOrNull() else null
        val localFile = if (!isContentUri) TempMediaCachePruner.resolveLocalFile(trimmed) else null

        if (!isContentUri && (localFile == null || !localFile.isFile || !localFile.canRead())) {
            return null
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            if (isContentUri && contentUri != null) {
                context.contentResolver.openInputStream(contentUri)?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, bounds)
                }
            } else if (localFile != null) {
                BitmapFactory.decodeFile(localFile.absolutePath, bounds)
            }
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOpts =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSizeCalculator(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
                if (preferredConfig != null) {
                    inPreferredConfig = preferredConfig
                }
            }

        val decoded =
            runCatching {
                if (isContentUri && contentUri != null) {
                    context.contentResolver.openInputStream(contentUri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, decodeOpts)
                    }
                } else if (localFile != null) {
                    BitmapFactory.decodeFile(localFile.absolutePath, decodeOpts)
                } else {
                    null
                }
            }.getOrNull() ?: return null

        val orientation =
            readExifOrientation(
                context = context,
                contentUri = contentUri,
                localFile = localFile,
            )
        return applyExifTransform(decoded, ExifOrientationPolicy.transformFor(orientation))
    }

    fun applyExifRotationForContentUri(
        context: Context,
        sourceUri: Uri,
        bitmap: Bitmap,
    ): Bitmap {
        val orientation = readExifOrientation(context = context, contentUri = sourceUri, localFile = null)
        return applyExifTransform(bitmap, ExifOrientationPolicy.transformFor(orientation))
    }

    private fun readExifOrientation(
        context: Context,
        contentUri: Uri?,
        localFile: File?,
    ): Int =
        runCatching {
            when {
                contentUri != null ->
                    context.contentResolver.openInputStream(contentUri)?.use { stream ->
                        ExifInterface(stream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                localFile != null ->
                    ExifInterface(localFile.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                else -> ExifInterface.ORIENTATION_NORMAL
            }
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifTransform(
        bitmap: Bitmap,
        transform: ExifTransform,
    ): Bitmap {
        if (transform.rotationDegrees == 0f && !transform.mirrorHorizontal) return bitmap
        val matrix = Matrix()
        if (transform.mirrorHorizontal) {
            matrix.postScale(-1f, 1f)
        }
        if (transform.rotationDegrees != 0f) {
            matrix.postRotate(transform.rotationDegrees)
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also { transformed ->
                if (transformed !== bitmap) bitmap.recycle()
            }
        }.getOrDefault(bitmap)
    }
}
