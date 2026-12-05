package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.wordway.shared.core.moments.SquarePhotoPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class PixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

data class PrivacyBlurResult(
    val payload: SquarePhotoPayload,
    val facesDetected: Int,
    val platesDetected: Int,
    val totalRegionsBlurred: Int,
    val usedDemoFallback: Boolean,
)

/**
 * Pure Kotlin geometry, license-plate band heuristic, and pixelation engine for on-device
 * Moments privacy protection (PRD §8.3, F-81, F-82).
 */
object PrivacyBlurEngine {
    private const val ANALYSIS_MAX_SIDE = 200
    private const val MIN_BLOCK_SIZE_PX = 12
    private const val MAX_BLOCK_SIZE_PX = 32

    fun expandAndClamp(
        rect: PixelRect,
        imageWidth: Int,
        imageHeight: Int,
        paddingRatio: Float = 0.14f,
    ): PixelRect {
        if (imageWidth <= 0 || imageHeight <= 0 || rect.isEmpty) {
            return PixelRect(0, 0, 0, 0)
        }
        val padX = (rect.width * paddingRatio).roundToInt()
        val padY = (rect.height * paddingRatio).roundToInt()
        val left = (rect.left - padX).coerceIn(0, imageWidth - 1)
        val top = (rect.top - padY).coerceIn(0, imageHeight - 1)
        val right = (rect.right + padX).coerceIn(left + 1, imageWidth)
        val bottom = (rect.bottom + padY).coerceIn(top + 1, imageHeight)
        return PixelRect(left = left, top = top, right = right, bottom = bottom)
    }

    fun mergeOverlappingRegions(
        regions: List<PixelRect>,
        imageWidth: Int,
        imageHeight: Int,
    ): List<PixelRect> {
        if (regions.isEmpty() || imageWidth <= 0 || imageHeight <= 0) return emptyList()
        val pending =
            regions
                .map { r ->
                    PixelRect(
                        left = r.left.coerceIn(0, imageWidth),
                        top = r.top.coerceIn(0, imageHeight),
                        right = r.right.coerceIn(0, imageWidth),
                        bottom = r.bottom.coerceIn(0, imageHeight),
                    )
                }.filterNot { it.isEmpty }
                .toMutableList()

        var mergedAny = true
        while (mergedAny) {
            mergedAny = false
            var i = 0
            while (i < pending.size) {
                var j = i + 1
                while (j < pending.size) {
                    if (intersects(pending[i], pending[j])) {
                        pending[i] = union(pending[i], pending[j])
                        pending.removeAt(j)
                        mergedAny = true
                    } else {
                        j += 1
                    }
                }
                i += 1
            }
        }
        return pending
    }

    /**
     * Heuristic license-plate detector operating on ARGB pixel buffers.
     * Scans the lower visual bands for high-contrast rectangular alphanumeric strips with
     * plate-like aspect ratios (1-line car and 2-line motorbike plates).
     */
    fun detectLicensePlateRegions(
        pixels: IntArray,
        width: Int,
        height: Int,
    ): List<PixelRect> {
        if (width < 32 || height < 32 || pixels.size < width * height) return emptyList()

        val scale = max(width, height).toFloat() / ANALYSIS_MAX_SIDE.toFloat()
        val gridW = if (scale > 1f) (width / scale).roundToInt().coerceAtLeast(32) else width
        val gridH = if (scale > 1f) (height / scale).roundToInt().coerceAtLeast(32) else height

        val lum = IntArray(gridW * gridH)
        for (gy in 0 until gridH) {
            val sy = ((gy * height) / gridH).coerceIn(0, height - 1)
            val srcRow = sy * width
            val dstRow = gy * gridW
            for (gx in 0 until gridW) {
                val sx = ((gx * width) / gridW).coerceIn(0, width - 1)
                val c = pixels[srcRow + sx]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                lum[dstRow + gx] = (299 * r + 587 * g + 114 * b) / 1000
            }
        }

        val cellW = max(6, gridW / 24)
        val cellH = max(6, gridH / 24)
        val cols = (gridW + cellW - 1) / cellW
        val rows = (gridH + cellH - 1) / cellH
        val startRow = ((gridH * 0.35f).toInt() / cellH).coerceIn(0, rows - 1)
        val endRow = ((gridH * 0.96f).toInt() / cellH).coerceIn(startRow, rows - 1)

        val active = BooleanArray(rows * cols)
        for (r in startRow..endRow) {
            val y0 = r * cellH
            val y1 = min(y0 + cellH, gridH)
            for (c in 0 until cols) {
                val x0 = c * cellW
                val x1 = min(x0 + cellW, gridW)
                val area = (x1 - x0) * (y1 - y0)
                if (area <= 0) continue

                var brightCount = 0
                var darkCount = 0
                var transitions = 0
                for (y in y0 until y1) {
                    val rowOffset = y * gridW
                    var prev = lum[rowOffset + x0]
                    for (x in x0 until x1) {
                        val v = lum[rowOffset + x]
                        if (v >= 155) brightCount += 1
                        if (v <= 100) darkCount += 1
                        if (x > x0 && abs(v - prev) >= 55) {
                            transitions += 1
                        }
                        prev = v
                    }
                }
                val brightRatio = brightCount.toFloat() / area
                val darkRatio = darkCount.toFloat() / area
                val edgeDensity = transitions.toFloat() / area
                if (brightRatio >= 0.24f && darkRatio >= 0.10f && edgeDensity >= 0.08f) {
                    active[r * cols + c] = true
                }
            }
        }

        val visited = BooleanArray(rows * cols)
        val candidates = mutableListOf<PixelRect>()
        val queueR = IntArray(rows * cols)
        val queueC = IntArray(rows * cols)

        for (r in startRow..endRow) {
            for (c in 0 until cols) {
                val idx = r * cols + c
                if (!active[idx] || visited[idx]) continue

                var head = 0
                var tail = 0
                queueR[tail] = r
                queueC[tail] = c
                tail += 1
                visited[idx] = true

                var minC = c
                var maxC = c
                var minR = r
                var maxR = r
                var cellCount = 0

                while (head < tail) {
                    val cr = queueR[head]
                    val cc = queueC[head]
                    head += 1
                    cellCount += 1
                    if (cc < minC) minC = cc
                    if (cc > maxC) maxC = cc
                    if (cr < minR) minR = cr
                    if (cr > maxR) maxR = cr

                    for (dr in -1..1) {
                        for (dc in -1..1) {
                            if (dr == 0 && dc == 0) continue
                            val nr = cr + dr
                            val nc = cc + dc
                            if (nr in startRow..endRow && nc in 0 until cols) {
                                val nIdx = nr * cols + nc
                                if (active[nIdx] && !visited[nIdx]) {
                                    visited[nIdx] = true
                                    queueR[tail] = nr
                                    queueC[tail] = nc
                                    tail += 1
                                }
                            }
                        }
                    }
                }

                if (cellCount < 3) continue
                val gx0 = minC * cellW
                val gy0 = minR * cellH
                val gx1 = min((maxC + 1) * cellW, gridW)
                val gy1 = min((maxR + 1) * cellH, gridH)
                val bw = gx1 - gx0
                val bh = gy1 - gy0
                if (bw <= 0 || bh <= 0) continue

                val aspect = bw.toFloat() / bh.toFloat()
                val widthFrac = bw.toFloat() / gridW.toFloat()
                val heightFrac = bh.toFloat() / gridH.toFloat()
                if (aspect in 1.35f..6.5f && widthFrac in 0.12f..0.78f && heightFrac in 0.04f..0.30f) {
                    val raw =
                        PixelRect(
                            left = (gx0 * width) / gridW,
                            top = (gy0 * height) / gridH,
                            right = (gx1 * width) / gridW,
                            bottom = (gy1 * height) / gridH,
                        )
                    candidates.add(expandAndClamp(raw, width, height, paddingRatio = 0.10f))
                }
            }
        }

        return mergeOverlappingRegions(candidates, width, height)
    }

    /**
     * Irreversibly obscures each target region using averaged mosaic block pixelation.
     * Pixels outside the target rectangles are left untouched.
     */
    fun pixelateRegions(
        pixels: IntArray,
        width: Int,
        height: Int,
        regions: List<PixelRect>,
        blockSize: Int? = null,
    ) {
        if (width <= 0 || height <= 0 || pixels.size < width * height) return

        for (region in regions) {
            if (region.isEmpty) continue
            val left = region.left.coerceIn(0, width - 1)
            val top = region.top.coerceIn(0, height - 1)
            val right = region.right.coerceIn(left + 1, width)
            val bottom = region.bottom.coerceIn(top + 1, height)

            val step =
                (
                    blockSize
                        ?: (min(right - left, bottom - top) / 5).coerceIn(MIN_BLOCK_SIZE_PX, MAX_BLOCK_SIZE_PX)
                ).coerceAtLeast(2)

            var y = top
            while (y < bottom) {
                val endY = min(y + step, bottom)
                var x = left
                while (x < right) {
                    val endX = min(x + step, right)
                    var sumA = 0L
                    var sumR = 0L
                    var sumG = 0L
                    var sumB = 0L
                    var count = 0
                    for (py in y until endY) {
                        val rowOffset = py * width
                        for (px in x until endX) {
                            val c = pixels[rowOffset + px]
                            sumA += (c ushr 24) and 0xFF
                            sumR += (c ushr 16) and 0xFF
                            sumG += (c ushr 8) and 0xFF
                            sumB += c and 0xFF
                            count += 1
                        }
                    }
                    if (count > 0) {
                        val avgColor =
                            ((sumA / count).toInt() shl 24) or
                                ((sumR / count).toInt() shl 16) or
                                ((sumG / count).toInt() shl 8) or
                                (sumB / count).toInt()
                        for (py in y until endY) {
                            val rowOffset = py * width
                            for (px in x until endX) {
                                pixels[rowOffset + px] = avgColor
                            }
                        }
                    }
                    x += step
                }
                y += step
            }
        }
    }

    fun buildDemoFallbackPayload(
        cardId: String,
        applyPrivacyBlur: Boolean,
    ): SquarePhotoPayload =
        SquarePhotoPayload(
            localUri = "demo://moments/square_$cardId.webp",
            contentType = "image/webp",
            widthPx = AndroidMomentPhotoProcessor.MAX_SQUARE_SIDE_PX,
            heightPx = AndroidMomentPhotoProcessor.MAX_SQUARE_SIDE_PX,
            byteSize = 64_000,
            sha256 = AndroidMomentPhotoProcessor.sha256Hex("moment:$cardId:$applyPrivacyBlur".encodeToByteArray()),
            exifStripped = true,
            facePlateBlurApplied = applyPrivacyBlur,
        )

    private fun intersects(
        a: PixelRect,
        b: PixelRect,
    ): Boolean = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private fun union(
        a: PixelRect,
        b: PixelRect,
    ): PixelRect =
        PixelRect(
            left = min(a.left, b.left),
            top = min(a.top, b.top),
            right = max(a.right, b.right),
            bottom = max(a.bottom, b.bottom),
        )
}

/**
 * On-device ML Kit Face Detection + license-plate heuristic blur processor for Android Moments.
 * Runs locally on device before PublicMoment or DirectMoment uploads and strips all EXIF metadata.
 */
class AndroidPrivacyBlurProcessor(
    private val context: Context,
) {
    suspend fun prepareMomentPhoto(
        sourceUriString: String?,
        fallbackCardId: String,
        applyPrivacyBlur: Boolean = true,
    ): PrivacyBlurResult =
        withContext(Dispatchers.IO) {
            val decoded = decodeSourceBitmap(sourceUriString)
            if (decoded == null) {
                return@withContext PrivacyBlurResult(
                    payload =
                        PrivacyBlurEngine.buildDemoFallbackPayload(
                            cardId = fallbackCardId,
                            applyPrivacyBlur = applyPrivacyBlur,
                        ),
                    facesDetected = 0,
                    platesDetected = 0,
                    totalRegionsBlurred = 0,
                    usedDemoFallback = true,
                )
            }

            val spec = AndroidMomentPhotoProcessor.computeSquareCropSpec(decoded.width, decoded.height)
            val cropped = Bitmap.createBitmap(decoded, spec.left, spec.top, spec.side, spec.side)
            if (cropped != decoded) {
                decoded.recycle()
            }
            val scaled =
                if (spec.outputSide != spec.side) {
                    Bitmap.createScaledBitmap(cropped, spec.outputSide, spec.outputSide, true).also {
                        if (it != cropped) cropped.recycle()
                    }
                } else {
                    cropped
                }
            val mutable = scaled.copy(Bitmap.Config.ARGB_8888, true)
            if (mutable != scaled) {
                scaled.recycle()
            }

            var facesDetected = 0
            var platesDetected = 0
            var totalBlurred = 0

            try {
                if (applyPrivacyBlur) {
                    val width = mutable.width
                    val height = mutable.height
                    val pixels = IntArray(width * height)
                    mutable.getPixels(pixels, 0, width, 0, 0, width, height)

                    val faceBoxes =
                        detectFacesOnDevice(mutable).map { face ->
                            val box = face.boundingBox
                            PrivacyBlurEngine.expandAndClamp(
                                rect = PixelRect(box.left, box.top, box.right, box.bottom),
                                imageWidth = width,
                                imageHeight = height,
                                paddingRatio = 0.14f,
                            )
                        }
                    facesDetected = faceBoxes.size

                    val plateBoxes = PrivacyBlurEngine.detectLicensePlateRegions(pixels, width, height)
                    platesDetected = plateBoxes.size

                    val merged =
                        PrivacyBlurEngine.mergeOverlappingRegions(
                            regions = faceBoxes + plateBoxes,
                            imageWidth = width,
                            imageHeight = height,
                        )
                    totalBlurred = merged.size
                    if (merged.isNotEmpty()) {
                        PrivacyBlurEngine.pixelateRegions(
                            pixels = pixels,
                            width = width,
                            height = height,
                            regions = merged,
                        )
                        mutable.setPixels(pixels, 0, width, 0, 0, width, height)
                    }
                }

                val dir = File(context.filesDir, "moments_photos").apply { mkdirs() }
                val useWebp = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                val format = if (useWebp) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
                val ext = if (useWebp) "webp" else "jpg"
                val contentType = if (useWebp) "image/webp" else "image/jpeg"
                val outFile = File(dir, "moment-blur-${UUID.randomUUID()}.$ext")

                FileOutputStream(outFile).use { out ->
                    mutable.compress(format, AndroidMomentPhotoProcessor.COMPRESSION_QUALITY, out)
                }
                val bytes = outFile.readBytes()
                val sha256 = AndroidMomentPhotoProcessor.sha256Hex(bytes)

                PrivacyBlurResult(
                    payload =
                        SquarePhotoPayload(
                            localUri = outFile.toURI().toString(),
                            contentType = contentType,
                            widthPx = spec.outputSide,
                            heightPx = spec.outputSide,
                            byteSize = bytes.size,
                            sha256 = sha256,
                            exifStripped = true,
                            facePlateBlurApplied = applyPrivacyBlur,
                            photoBytes = bytes,
                        ),
                    facesDetected = facesDetected,
                    platesDetected = platesDetected,
                    totalRegionsBlurred = totalBlurred,
                    usedDemoFallback = false,
                )
            } finally {
                mutable.recycle()
            }
        }

    private fun decodeSourceBitmap(sourceUriString: String?): Bitmap? {
        if (sourceUriString.isNullOrBlank() || sourceUriString.startsWith("demo://")) {
            return null
        }
        return runCatching {
            val uri = Uri.parse(sourceUriString)
            when (uri.scheme) {
                "content" ->
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                "file" -> uri.path?.let { BitmapFactory.decodeFile(it) }
                null -> File(sourceUriString).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.absolutePath) }
                else -> null
            }
        }.getOrNull()
    }

    private suspend fun detectFacesOnDevice(bitmap: Bitmap): List<Face> =
        runCatching {
            val options =
                FaceDetectorOptions
                    .Builder()
                    .setMinFaceSize(0.08f)
                    .build()
            val detector = FaceDetection.getClient(options)
            try {
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                suspendCancellableCoroutine<List<Face>> { continuation ->
                    detector
                        .process(inputImage)
                        .addOnSuccessListener { faces ->
                            if (continuation.isActive) continuation.resume(faces)
                        }.addOnFailureListener {
                            if (continuation.isActive) continuation.resume(emptyList())
                        }.addOnCanceledListener {
                            if (continuation.isActive) continuation.resume(emptyList())
                        }
                }
            } finally {
                detector.close()
            }
        }.getOrDefault(emptyList())
}
