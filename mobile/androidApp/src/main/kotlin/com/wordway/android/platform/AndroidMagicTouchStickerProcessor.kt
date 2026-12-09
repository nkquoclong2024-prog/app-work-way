package com.wordway.android.platform

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.components.containers.NormalizedKeypoint
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.interactivesegmenterlegacy.InteractiveSegmenterLegacy
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import com.wordway.shared.core.ask.ObjectCutoutPort
import com.wordway.shared.core.ask.ObjectStickerResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class StickerMask(
    val width: Int,
    val height: Int,
    val foregroundConfidence: FloatArray,
)

data class SubjectCandidateMask(
    val startX: Int,
    val startY: Int,
    val width: Int,
    val height: Int,
    val confidenceMask: FloatArray,
)

internal data class MaskDiagnosticStats(
    val tapConfidence: Float,
    val borderMean: Float,
    val coverage: Float,
)

data class ComposedStickerBuffer(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val foregroundCoverage: Float,
)

data class StickerCutoutResult(
    val stickerUri: String?,
    val usedMagicTouch: Boolean,
    val foregroundCoverage: Float = 0f,
)

/**
 * Pure-Kotlin pixel compositor that converts a MagicTouch foreground confidence mask into a
 * tightly framed, transparent-background die-cut sticker with anti-aliased edges, crisp white
 * sticker contour, and a soft warm contact shadow (O(W*H) exact Euclidean distance transform).
 */
object MagicTouchStickerCompositor {
    private const val MIN_FOREGROUND_COVERAGE = 0.005f
    private const val MAX_FOREGROUND_COVERAGE = 0.985f
    private const val SOFT_ALPHA_LOW = 0.25f
    private const val SOFT_ALPHA_HIGH = 0.60f
    private const val SHADOW_RED = 43
    private const val SHADOW_GREEN = 27
    private const val SHADOW_BLUE = 18
    private const val SHADOW_MAX_ALPHA = 0.16f

    fun isStickerPhotoUri(uri: String?): Boolean {
        val normalized = uri?.trim()?.lowercase() ?: return false
        return normalized.contains("sticker-obj-") && normalized.endsWith(".png")
    }

    private fun sampleTapMeanConfidence(
        mask: FloatArray,
        width: Int,
        height: Int,
        centerX: Int,
        centerY: Int,
    ): Float {
        if (width <= 0 || height <= 0 || mask.size < width * height) return 0f
        var sum = 0f
        var count = 0
        for (dy in -1..1) {
            val py = (centerY + dy).coerceIn(0, height - 1)
            for (dx in -1..1) {
                val px = (centerX + dx).coerceIn(0, width - 1)
                sum += mask[py * width + px]
                count++
            }
        }
        return if (count > 0) sum / count else 0f
    }

    internal fun computeMaskDiagnostics(
        rawMask: FloatArray,
        width: Int,
        height: Int,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
    ): MaskDiagnosticStats {
        if (width <= 0 || height <= 0 || rawMask.size < width * height) {
            return MaskDiagnosticStats(tapConfidence = 0f, borderMean = 0f, coverage = 0f)
        }
        val tx = (tapNormalizedX.coerceIn(0f, 1f) * (width - 1)).roundToInt()
        val ty = (tapNormalizedY.coerceIn(0f, 1f) * (height - 1)).roundToInt()
        val tapConf = sampleTapMeanConfidence(rawMask, width, height, tx, ty)

        val borderIndices =
            intArrayOf(
                0,
                width - 1,
                (height - 1) * width,
                (height - 1) * width + (width - 1),
                width / 2,
                (height - 1) * width + width / 2,
                (height / 2) * width,
                (height / 2) * width + (width - 1),
            )
        var borderSum = 0f
        for (idx in borderIndices) {
            borderSum += rawMask[idx.coerceIn(0, rawMask.lastIndex)]
        }
        val borderMean = borderSum / borderIndices.size

        val total = width * height
        var fgPixels = 0
        for (i in 0 until total) {
            if (rawMask[i] >= 0.42f) fgPixels++
        }
        val coverage = fgPixels.toFloat() / total.toFloat()
        return MaskDiagnosticStats(
            tapConfidence = tapConf,
            borderMean = borderMean,
            coverage = coverage,
        )
    }

    /**
     * Guards single-channel `magic_touch.tflite` (`--output=segment_back`) masks against
     * inverted polarity by checking border corners against the tapped object region.
     */
    fun resolveForegroundConfidenceMask(
        rawMask: FloatArray,
        width: Int,
        height: Int,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        channelCount: Int = 1,
    ): FloatArray {
        if (width <= 0 || height <= 0 || rawMask.size < width * height) return rawMask
        if (channelCount > 1) return rawMask
        val stats =
            computeMaskDiagnostics(
                rawMask = rawMask,
                width = width,
                height = height,
                tapNormalizedX = tapNormalizedX,
                tapNormalizedY = tapNormalizedY,
            )
        return if (stats.borderMean > 0.65f && stats.tapConfidence < 0.35f) {
            FloatArray(rawMask.size) { i -> (1f - rawMask[i]).coerceIn(0f, 1f) }
        } else {
            rawMask
        }
    }

    /**
     * Selects the ML Kit [SubjectCandidateMask] whose bounding box and confidence mask best
     * cover `(tapNormalizedX, tapNormalizedY)`, projecting it onto full-image dimensions, or
     * falls back to the combined foreground mask when the tap lies outside individual subjects.
     */
    fun selectAndProjectSubjectMask(
        imageWidth: Int,
        imageHeight: Int,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        subjects: List<SubjectCandidateMask>,
        foregroundMask: FloatArray?,
    ): StickerMask? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        val tapX = (tapNormalizedX.coerceIn(0f, 1f) * (imageWidth - 1)).roundToInt()
        val tapY = (tapNormalizedY.coerceIn(0f, 1f) * (imageHeight - 1)).roundToInt()

        var bestSubject: SubjectCandidateMask? = null
        var bestTapConf = -1f
        var bestArea = Int.MAX_VALUE

        for (subject in subjects) {
            if (subject.width <= 0 || subject.height <= 0) continue
            if (subject.confidenceMask.size < subject.width * subject.height) continue
            val inX = tapX in subject.startX until (subject.startX + subject.width)
            val inY = tapY in subject.startY until (subject.startY + subject.height)
            if (!inX || !inY) continue

            val localX = tapX - subject.startX
            val localY = tapY - subject.startY
            val tapConf =
                sampleTapMeanConfidence(
                    mask = subject.confidenceMask,
                    width = subject.width,
                    height = subject.height,
                    centerX = localX,
                    centerY = localY,
                )
            val area = subject.width * subject.height
            val beatsCurrent =
                tapConf > bestTapConf + 0.05f ||
                    (tapConf >= bestTapConf - 0.05f && area < bestArea)
            if (tapConf >= 0.20f && beatsCurrent) {
                bestSubject = subject
                bestTapConf = tapConf
                bestArea = area
            }
        }

        if (bestSubject != null) {
            return projectSubjectToFullMask(bestSubject, imageWidth, imageHeight)
        }

        if (foregroundMask != null && foregroundMask.size >= imageWidth * imageHeight) {
            return StickerMask(
                width = imageWidth,
                height = imageHeight,
                foregroundConfidence = foregroundMask,
            )
        }

        val nearestSubject =
            subjects
                .filter { it.width > 0 && it.height > 0 && it.confidenceMask.size >= it.width * it.height }
                .minByOrNull { s ->
                    val cx = s.startX + s.width * 0.5f
                    val cy = s.startY + s.height * 0.5f
                    val dx = cx - tapX
                    val dy = cy - tapY
                    dx * dx + dy * dy
                }
        return nearestSubject?.let { projectSubjectToFullMask(it, imageWidth, imageHeight) }
    }

    private fun projectSubjectToFullMask(
        subject: SubjectCandidateMask,
        imageWidth: Int,
        imageHeight: Int,
    ): StickerMask {
        val full = FloatArray(imageWidth * imageHeight)
        for (sy in 0 until subject.height) {
            val dstY = subject.startY + sy
            if (dstY !in 0 until imageHeight) continue
            val srcRow = sy * subject.width
            val dstRow = dstY * imageWidth
            for (sx in 0 until subject.width) {
                val dstX = subject.startX + sx
                if (dstX !in 0 until imageWidth) continue
                full[dstRow + dstX] = subject.confidenceMask[srcRow + sx].coerceIn(0f, 1f)
            }
        }
        return StickerMask(width = imageWidth, height = imageHeight, foregroundConfidence = full)
    }

    fun composeDieCutSticker(
        sourcePixels: IntArray,
        sourceWidth: Int,
        sourceHeight: Int,
        mask: StickerMask,
        outputSizePx: Int = 512,
        borderRadiusFraction: Float = 0.030f,
    ): ComposedStickerBuffer? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || outputSizePx <= 0) return null
        if (sourcePixels.size < sourceWidth * sourceHeight) return null
        if (mask.width <= 0 || mask.height <= 0) return null
        if (mask.foregroundConfidence.size < mask.width * mask.height) return null

        val totalSource = sourceWidth * sourceHeight
        val sourceAlpha = IntArray(totalSource)
        var fgCount = 0
        var minX = sourceWidth
        var minY = sourceHeight
        var maxX = -1
        var maxY = -1

        for (y in 0 until sourceHeight) {
            val my = ((y + 0.5f) * mask.height / sourceHeight) - 0.5f
            val rowOffset = y * sourceWidth
            for (x in 0 until sourceWidth) {
                val mx = ((x + 0.5f) * mask.width / sourceWidth) - 0.5f
                val conf = sampleMaskBilinear(mask, mx, my)
                val alphaFloat = smoothstep(SOFT_ALPHA_LOW, SOFT_ALPHA_HIGH, conf)
                val alpha = (alphaFloat * 255f).roundToInt().coerceIn(0, 255)
                sourceAlpha[rowOffset + x] = alpha
                if (alpha >= 128) {
                    fgCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }

        val coverage = fgCount.toFloat() / totalSource.toFloat()
        if (coverage < MIN_FOREGROUND_COVERAGE || coverage > MAX_FOREGROUND_COVERAGE || maxX < minX || maxY < minY) {
            return null
        }

        val boxW = (maxX - minX + 1).toFloat()
        val boxH = (maxY - minY + 1).toFloat()
        val boxCenterX = (minX + maxX + 1) * 0.5f
        val boxCenterY = (minY + maxY + 1) * 0.5f
        val borderPx = (outputSizePx * borderRadiusFraction).coerceIn(5f, 18f)
        val shadowOffsetY = borderPx * 0.42f
        val shadowBlur = borderPx * 0.55f

        // Reserve room around the tight object bounds for the white die-cut outline and drop shadow
        val safeMarginPx = borderPx + shadowBlur + shadowOffsetY + 6f
        val usableSpan = (outputSizePx - safeMarginPx * 2f).coerceAtLeast(outputSizePx * 0.5f)
        val scale = usableSpan / max(boxW, boxH)
        val outCenterX = outputSizePx * 0.5f
        val outCenterY = outputSizePx * 0.5f - shadowOffsetY * 0.35f

        val totalOut = outputSizePx * outputSizePx
        val sampledR = IntArray(totalOut)
        val sampledG = IntArray(totalOut)
        val sampledB = IntArray(totalOut)
        val sampledA = IntArray(totalOut)
        val solidFg = BooleanArray(totalOut)

        for (oy in 0 until outputSizePx) {
            val sy = boxCenterY + (oy + 0.5f - outCenterY) / scale - 0.5f
            val rowOffset = oy * outputSizePx
            for (ox in 0 until outputSizePx) {
                val sx = boxCenterX + (ox + 0.5f - outCenterX) / scale - 0.5f
                if (sx < -0.5f || sx > sourceWidth - 0.5f || sy < -0.5f || sy > sourceHeight - 0.5f) {
                    continue
                }
                val idx = rowOffset + ox
                val a = sampleAlphaBilinear(sourceAlpha, sourceWidth, sourceHeight, sx, sy)
                if (a > 0) {
                    val argb = sampleRgbBilinear(sourcePixels, sourceWidth, sourceHeight, sx, sy)
                    sampledR[idx] = (argb ushr 16) and 0xFF
                    sampledG[idx] = (argb ushr 8) and 0xFF
                    sampledB[idx] = argb and 0xFF
                    sampledA[idx] = a
                    if (a >= 128) {
                        solidFg[idx] = true
                    }
                }
            }
        }

        // Exact O(W*H) Euclidean distance field to the nearest solid foreground pixel
        val distField = computeEuclideanDistanceField(solidFg, outputSizePx, outputSizePx)

        val outPixels = IntArray(totalOut)
        val shiftY = shadowOffsetY.roundToInt().coerceAtLeast(1)
        for (oy in 0 until outputSizePx) {
            val rowOffset = oy * outputSizePx
            val shadowSrcY = (oy - shiftY).coerceIn(0, outputSizePx - 1)
            val shadowRowOffset = shadowSrcY * outputSizePx
            for (ox in 0 until outputSizePx) {
                val idx = rowOffset + ox
                val d = distField[idx]
                val dShadow = distField[shadowRowOffset + ox]

                // 1. Soft warm drop shadow beneath the sticker outline
                val shadowAlpha =
                    smoothstep(borderPx + shadowBlur, (borderPx - 1f).coerceAtLeast(0f), dShadow) * SHADOW_MAX_ALPHA

                // 2. Crisp pure-white die-cut sticker border
                val borderAlpha = smoothstep(borderPx + 1.5f, (borderPx - 1.2f).coerceAtLeast(0f), d)

                // 3. Foreground object pixels
                val fgAlpha = sampledA[idx] / 255f

                if (shadowAlpha <= 0.001f && borderAlpha <= 0.001f && fgAlpha <= 0.001f) {
                    outPixels[idx] = 0
                    continue
                }

                // Porter-Duff SRC_OVER: shadow -> white border -> foreground object
                var premulR = SHADOW_RED * shadowAlpha
                var premulG = SHADOW_GREEN * shadowAlpha
                var premulB = SHADOW_BLUE * shadowAlpha
                var accA = shadowAlpha

                if (borderAlpha > 0f) {
                    val inv = 1f - borderAlpha
                    premulR = 255f * borderAlpha + premulR * inv
                    premulG = 255f * borderAlpha + premulG * inv
                    premulB = 255f * borderAlpha + premulB * inv
                    accA = borderAlpha + accA * inv
                }

                if (fgAlpha > 0f) {
                    val inv = 1f - fgAlpha
                    premulR = sampledR[idx] * fgAlpha + premulR * inv
                    premulG = sampledG[idx] * fgAlpha + premulG * inv
                    premulB = sampledB[idx] * fgAlpha + premulB * inv
                    accA = fgAlpha + accA * inv
                }

                val outA = (accA * 255f).roundToInt().coerceIn(0, 255)
                if (outA == 0) {
                    outPixels[idx] = 0
                } else {
                    val r = (premulR / accA).roundToInt().coerceIn(0, 255)
                    val g = (premulG / accA).roundToInt().coerceIn(0, 255)
                    val b = (premulB / accA).roundToInt().coerceIn(0, 255)
                    outPixels[idx] = (outA shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }

        return ComposedStickerBuffer(
            width = outputSizePx,
            height = outputSizePx,
            argbPixels = outPixels,
            foregroundCoverage = coverage,
        )
    }

    private fun sampleMaskBilinear(
        mask: StickerMask,
        x: Float,
        y: Float,
    ): Float {
        val cx = x.coerceIn(0f, (mask.width - 1).toFloat())
        val cy = y.coerceIn(0f, (mask.height - 1).toFloat())
        val x0 = floor(cx).toInt()
        val y0 = floor(cy).toInt()
        val x1 = min(x0 + 1, mask.width - 1)
        val y1 = min(y0 + 1, mask.height - 1)
        val fx = cx - x0
        val fy = cy - y0
        val row0 = y0 * mask.width
        val row1 = y1 * mask.width
        val v00 = mask.foregroundConfidence[row0 + x0]
        val v10 = mask.foregroundConfidence[row0 + x1]
        val v01 = mask.foregroundConfidence[row1 + x0]
        val v11 = mask.foregroundConfidence[row1 + x1]
        val top = v00 + (v10 - v00) * fx
        val bottom = v01 + (v11 - v01) * fx
        return top + (bottom - top) * fy
    }

    private fun sampleAlphaBilinear(
        alpha: IntArray,
        w: Int,
        h: Int,
        x: Float,
        y: Float,
    ): Int {
        val cx = x.coerceIn(0f, (w - 1).toFloat())
        val cy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt()
        val y0 = floor(cy).toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = cx - x0
        val fy = cy - y0
        val row0 = y0 * w
        val row1 = y1 * w
        val v00 = alpha[row0 + x0]
        val v10 = alpha[row0 + x1]
        val v01 = alpha[row1 + x0]
        val v11 = alpha[row1 + x1]
        val top = v00 + (v10 - v00) * fx
        val bottom = v01 + (v11 - v01) * fx
        return (top + (bottom - top) * fy).roundToInt().coerceIn(0, 255)
    }

    private fun sampleRgbBilinear(
        pixels: IntArray,
        w: Int,
        h: Int,
        x: Float,
        y: Float,
    ): Int {
        val cx = x.coerceIn(0f, (w - 1).toFloat())
        val cy = y.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt()
        val y0 = floor(cy).toInt()
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val fx = cx - x0
        val fy = cy - y0
        val row0 = y0 * w
        val row1 = y1 * w
        val c00 = pixels[row0 + x0]
        val c10 = pixels[row0 + x1]
        val c01 = pixels[row1 + x0]
        val c11 = pixels[row1 + x1]

        fun lerpChannel(shift: Int): Int {
            val a = (c00 ushr shift) and 0xFF
            val b = (c10 ushr shift) and 0xFF
            val c = (c01 ushr shift) and 0xFF
            val d = (c11 ushr shift) and 0xFF
            val top = a + (b - a) * fx
            val bottom = c + (d - c) * fx
            return (top + (bottom - top) * fy).roundToInt().coerceIn(0, 255)
        }

        val r = lerpChannel(16)
        val g = lerpChannel(8)
        val b = lerpChannel(0)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /**
     * Felzenszwalb-Huttenlocher exact O(W*H) 2D Euclidean Distance Transform.
     */
    private fun computeEuclideanDistanceField(
        mask: BooleanArray,
        width: Int,
        height: Int,
    ): FloatArray {
        val inf = (width + height).toFloat() * (width + height).toFloat()
        val f = FloatArray(width * height) { i -> if (mask[i]) 0f else inf }
        val maxDim = max(width, height)
        val v = IntArray(maxDim)
        val z = FloatArray(maxDim + 1)
        val lineIn = FloatArray(maxDim)
        val lineOut = FloatArray(maxDim)

        // Vertical pass (columns)
        for (x in 0 until width) {
            for (y in 0 until height) {
                lineIn[y] = f[y * width + x]
            }
            dt1d(lineIn, lineOut, height, v, z)
            for (y in 0 until height) {
                f[y * width + x] = lineOut[y]
            }
        }

        // Horizontal pass (rows) + sqrt
        val dist = FloatArray(width * height)
        for (y in 0 until height) {
            val rowOffset = y * width
            for (x in 0 until width) {
                lineIn[x] = f[rowOffset + x]
            }
            dt1d(lineIn, lineOut, width, v, z)
            for (x in 0 until width) {
                dist[rowOffset + x] = sqrt(lineOut[x].coerceAtLeast(0f))
            }
        }
        return dist
    }

    private fun dt1d(
        f: FloatArray,
        d: FloatArray,
        n: Int,
        v: IntArray,
        z: FloatArray,
    ) {
        var k = 0
        v[0] = 0
        z[0] = Float.NEGATIVE_INFINITY
        z[1] = Float.POSITIVE_INFINITY
        for (q in 1 until n) {
            var s = ((f[q] + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            while (s <= z[k]) {
                k--
                s = ((f[q] + q * q) - (f[v[k]] + v[k] * v[k])) / (2f * (q - v[k]))
            }
            k++
            v[k] = q
            z[k] = s
            z[k + 1] = Float.POSITIVE_INFINITY
        }
        k = 0
        for (q in 0 until n) {
            while (z[k + 1] < q) {
                k++
            }
            val diff = q - v[k]
            d[q] = diff * diff + f[v[k]]
        }
    }

    private fun smoothstep(
        edge0: Float,
        edge1: Float,
        x: Float,
    ): Float {
        if (edge0 == edge1) return if (x < edge0) 0f else 1f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * On-device salient `ObjectSticker` segmenter using Google ML Kit Subject Segmentation as primary
 * extractor with hardened MediaPipe MagicTouch (`magic_touch.tflite`) fallback (`ADR-0015`).
 */
class AndroidMagicTouchStickerProcessor(
    private val context: Context,
) : AutoCloseable {
    private val mlKitLock = Any()
    private var mlKitSegmenter: SubjectSegmenter? = null

    private val segmenterLock = Any()
    private var segmenter: InteractiveSegmenterLegacy? = null

    private fun getOrCreateMlKitSegmenter(): SubjectSegmenter? =
        synchronized(mlKitLock) {
            mlKitSegmenter?.let { return it }
            runCatching {
                val subjectOptions =
                    SubjectSegmenterOptions.SubjectResultOptions
                        .Builder()
                        .enableConfidenceMask()
                        .build()
                val options =
                    SubjectSegmenterOptions
                        .Builder()
                        .enableForegroundConfidenceMask()
                        .enableMultipleSubjects(subjectOptions)
                        .build()
                SubjectSegmentation.getClient(options)
            }.onFailure { err ->
                Log.w(TAG, "ML Kit SubjectSegmenter init failed: ${err.javaClass.simpleName}: ${err.message}", err)
            }.getOrNull()
                ?.also { created ->
                    mlKitSegmenter = created
                }
        }

    private fun getOrCreateSegmenter(): InteractiveSegmenterLegacy? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        synchronized(segmenterLock) {
            segmenter?.let { return it }
            return runCatching {
                val baseOptions =
                    BaseOptions
                        .builder()
                        .setModelAssetPath(MAGIC_TOUCH_ASSET_PATH)
                        .build()
                val options =
                    InteractiveSegmenterLegacy.InteractiveSegmenterLegacyOptions
                        .builder()
                        .setBaseOptions(baseOptions)
                        .setOutputConfidenceMasks(true)
                        .setOutputCategoryMask(false)
                        .build()
                InteractiveSegmenterLegacy.createFromOptions(context, options)
            }.onFailure { err ->
                Log.w(TAG, "MagicTouch segmenter init failed: ${err.javaClass.simpleName}: ${err.message}", err)
            }.getOrNull()
                ?.also { created ->
                    segmenter = created
                }
        }
    }

    /**
     * Extracts a salient object sticker around `(tapNormalizedX, tapNormalizedY)` using ML Kit
     * Subject Segmentation first and falling back automatically to hardened `magic_touch.tflite`.
     */
    suspend fun segmentToSticker(
        sourceUriString: String,
        tapNormalizedX: Float = 0.5f,
        tapNormalizedY: Float = 0.5f,
        batterySaver: Boolean = false,
    ): StickerCutoutResult =
        withContext(Dispatchers.Default) {
            val trimmed = sourceUriString.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("demo://", ignoreCase = true)) {
                return@withContext StickerCutoutResult(stickerUri = null, usedMagicTouch = false)
            }

            val workingBitmap =
                decodeWorkingBitmap(trimmed, maxLongEdgePx = MAGIC_TOUCH_INPUT_MAX_EDGE_PX)
                    ?: return@withContext StickerCutoutResult(stickerUri = null, usedMagicTouch = false)

            try {
                val srcPixels = IntArray(workingBitmap.width * workingBitmap.height)
                workingBitmap.getPixels(
                    srcPixels,
                    0,
                    workingBitmap.width,
                    0,
                    0,
                    workingBitmap.width,
                    workingBitmap.height,
                )
                val outSize = if (batterySaver) STICKER_OUTPUT_BATTERY_SAVER_PX else STICKER_OUTPUT_SIZE_PX
                val clampedX = tapNormalizedX.coerceIn(0.05f, 0.95f)
                val clampedY = tapNormalizedY.coerceIn(0.05f, 0.95f)

                val composed =
                    segmentWithMlKit(
                        workingBitmap = workingBitmap,
                        srcPixels = srcPixels,
                        tapNormalizedX = clampedX,
                        tapNormalizedY = clampedY,
                        outputSizePx = outSize,
                    ) ?: segmentWithMagicTouch(
                        workingBitmap = workingBitmap,
                        srcPixels = srcPixels,
                        tapNormalizedX = clampedX,
                        tapNormalizedY = clampedY,
                        outputSizePx = outSize,
                    ) ?: return@withContext StickerCutoutResult(stickerUri = null, usedMagicTouch = false)

                writeStickerPng(composed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Throwable) {
                Log.w(TAG, "ObjectSticker segmentation failed: ${err.javaClass.simpleName}: ${err.message}", err)
                StickerCutoutResult(stickerUri = null, usedMagicTouch = false)
            } finally {
                workingBitmap.recycle()
            }
        }

    private suspend fun segmentWithMlKit(
        workingBitmap: Bitmap,
        srcPixels: IntArray,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        outputSizePx: Int,
    ): ComposedStickerBuffer? {
        val activeMlKit = getOrCreateMlKitSegmenter() ?: return null
        val inputImage = InputImage.fromBitmap(workingBitmap, 0)
        val result =
            try {
                withContext(Dispatchers.IO) {
                    val task =
                        synchronized(mlKitLock) {
                            if (mlKitSegmenter !== activeMlKit) return@synchronized null
                            activeMlKit.process(inputImage)
                        } ?: return@withContext null
                    Tasks.await(task, ML_KIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } ?: return null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (interrupted: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CancellationException("ML Kit SubjectSegmentation interrupted", interrupted)
            } catch (err: Throwable) {
                Log.w(
                    TAG,
                    "ML Kit SubjectSegmentation failed/timed out (${err.javaClass.simpleName}: ${err.message}); " +
                        "falling back to magic_touch.tflite",
                    err,
                )
                return null
            }

        val subjects =
            result.subjects.mapNotNull { subject ->
                val floats = copyFloatBuffer(subject.confidenceMask) ?: return@mapNotNull null
                SubjectCandidateMask(
                    startX = subject.startX,
                    startY = subject.startY,
                    width = subject.width,
                    height = subject.height,
                    confidenceMask = floats,
                )
            }
        val fgFloats = copyFloatBuffer(result.foregroundConfidenceMask)
        val selectedMask =
            MagicTouchStickerCompositor.selectAndProjectSubjectMask(
                imageWidth = workingBitmap.width,
                imageHeight = workingBitmap.height,
                tapNormalizedX = tapNormalizedX,
                tapNormalizedY = tapNormalizedY,
                subjects = subjects,
                foregroundMask = fgFloats,
            )
        if (selectedMask == null) {
            Log.w(
                TAG,
                "ML Kit SubjectSegmentation returned empty mask (subjects=${subjects.size}, " +
                    "hasFg=${fgFloats != null}); falling back to magic_touch.tflite",
            )
            return null
        }

        val composed =
            MagicTouchStickerCompositor.composeDieCutSticker(
                sourcePixels = srcPixels,
                sourceWidth = workingBitmap.width,
                sourceHeight = workingBitmap.height,
                mask = selectedMask,
                outputSizePx = outputSizePx,
            )
        if (composed == null) {
            val stats =
                MagicTouchStickerCompositor.computeMaskDiagnostics(
                    rawMask = selectedMask.foregroundConfidence,
                    width = selectedMask.width,
                    height = selectedMask.height,
                    tapNormalizedX = tapNormalizedX,
                    tapNormalizedY = tapNormalizedY,
                )
            Log.w(
                TAG,
                "ML Kit mask rejected by compositor (subjects=${subjects.size}, " +
                    "confAtTap=${stats.tapConfidence}, borderMean=${stats.borderMean}, " +
                    "coverage=${stats.coverage}); falling back to magic_touch.tflite",
            )
        }
        return composed
    }

    private fun segmentWithMagicTouch(
        workingBitmap: Bitmap,
        srcPixels: IntArray,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        outputSizePx: Int,
    ): ComposedStickerBuffer? {
        val activeSegmenter = getOrCreateSegmenter() ?: return null
        val pointRoi =
            InteractiveSegmenterLegacy.RegionOfInterest.create(
                NormalizedKeypoint.create(tapNormalizedX, tapNormalizedY),
            )
        val pointComposed =
            runMagicTouchRoi(
                activeSegmenter = activeSegmenter,
                workingBitmap = workingBitmap,
                srcPixels = srcPixels,
                roi = pointRoi,
                roiLabel = "point",
                tapNormalizedX = tapNormalizedX,
                tapNormalizedY = tapNormalizedY,
                outputSizePx = outputSizePx,
            )
        if (pointComposed != null) return pointComposed

        val delta = 0.04f
        val scribblePoints =
            listOf(
                NormalizedKeypoint.create((tapNormalizedX - delta).coerceIn(0.05f, 0.95f), tapNormalizedY),
                NormalizedKeypoint.create(tapNormalizedX, tapNormalizedY),
                NormalizedKeypoint.create((tapNormalizedX + delta).coerceIn(0.05f, 0.95f), tapNormalizedY),
                NormalizedKeypoint.create(tapNormalizedX, (tapNormalizedY - delta).coerceIn(0.05f, 0.95f)),
                NormalizedKeypoint.create(tapNormalizedX, (tapNormalizedY + delta).coerceIn(0.05f, 0.95f)),
            )
        val scribbleRoi = InteractiveSegmenterLegacy.RegionOfInterest.create(scribblePoints)
        return runMagicTouchRoi(
            activeSegmenter = activeSegmenter,
            workingBitmap = workingBitmap,
            srcPixels = srcPixels,
            roi = scribbleRoi,
            roiLabel = "scribble",
            tapNormalizedX = tapNormalizedX,
            tapNormalizedY = tapNormalizedY,
            outputSizePx = outputSizePx,
        )
    }

    private fun runMagicTouchRoi(
        activeSegmenter: InteractiveSegmenterLegacy,
        workingBitmap: Bitmap,
        srcPixels: IntArray,
        roi: InteractiveSegmenterLegacy.RegionOfInterest,
        roiLabel: String,
        tapNormalizedX: Float,
        tapNormalizedY: Float,
        outputSizePx: Int,
    ): ComposedStickerBuffer? {
        val result =
            synchronized(segmenterLock) {
                if (segmenter !== activeSegmenter) return null
                try {
                    activeSegmenter.segment(BitmapImageBuilder(workingBitmap).build(), roi)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Throwable) {
                    Log.w(
                        TAG,
                        "MagicTouch ($roiLabel) segment threw ${err.javaClass.simpleName}: ${err.message}",
                        err,
                    )
                    return null
                }
            }

        val masks = result.confidenceMasks().orElse(emptyList())
        val fgMaskImage =
            when {
                masks.size > 1 -> masks[1]
                masks.size == 1 -> masks[0]
                else -> {
                    Log.w(TAG, "MagicTouch ($roiLabel) returned empty confidence masks (masks.size=0)")
                    return null
                }
            }

        val maskWidth = fgMaskImage.width
        val maskHeight = fgMaskImage.height
        val rawBuffer =
            ByteBufferExtractor
                .extract(fgMaskImage)
                .asReadOnlyBuffer()
                .order(ByteOrder.nativeOrder())
        val floatBuffer = rawBuffer.asFloatBuffer()
        val rawFloats = FloatArray(floatBuffer.remaining())
        floatBuffer.get(rawFloats)

        val resolvedFloats =
            MagicTouchStickerCompositor.resolveForegroundConfidenceMask(
                rawMask = rawFloats,
                width = maskWidth,
                height = maskHeight,
                tapNormalizedX = tapNormalizedX,
                tapNormalizedY = tapNormalizedY,
                channelCount = masks.size,
            )

        val composed =
            MagicTouchStickerCompositor.composeDieCutSticker(
                sourcePixels = srcPixels,
                sourceWidth = workingBitmap.width,
                sourceHeight = workingBitmap.height,
                mask = StickerMask(width = maskWidth, height = maskHeight, foregroundConfidence = resolvedFloats),
                outputSizePx = outputSizePx,
            )
        if (composed == null) {
            val stats =
                MagicTouchStickerCompositor.computeMaskDiagnostics(
                    rawMask = resolvedFloats,
                    width = maskWidth,
                    height = maskHeight,
                    tapNormalizedX = tapNormalizedX,
                    tapNormalizedY = tapNormalizedY,
                )
            Log.w(
                TAG,
                "MagicTouch ($roiLabel) rejected (masks.size=${masks.size}, " +
                    "confAtTap=${stats.tapConfidence}, borderMean=${stats.borderMean}, " +
                    "coverage=${stats.coverage})",
            )
        }
        return composed
    }

    private fun writeStickerPng(composed: ComposedStickerBuffer): StickerCutoutResult {
        val stickerBitmap =
            Bitmap.createBitmap(
                composed.argbPixels,
                composed.width,
                composed.height,
                Bitmap.Config.ARGB_8888,
            )
        val photosDir = File(context.filesDir, "photos").apply { mkdirs() }
        val outFile = File(photosDir, "sticker-obj-${UUID.randomUUID()}.png")
        return try {
            FileOutputStream(outFile).use { out ->
                stickerBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            StickerCutoutResult(
                stickerUri = outFile.toURI().toString(),
                usedMagicTouch = true,
                foregroundCoverage = composed.foregroundCoverage,
            )
        } finally {
            stickerBitmap.recycle()
        }
    }

    private fun copyFloatBuffer(buffer: FloatBuffer?): FloatArray? {
        if (buffer == null) return null
        val dup = buffer.duplicate()
        dup.rewind()
        val count = dup.remaining()
        if (count <= 0) return null
        val out = FloatArray(count)
        dup.get(out)
        return out
    }

    fun pruneOrphanedStickers(
        retainedUris: Set<String>,
        maxFiles: Int = MAX_ORPHAN_STICKER_FILES,
        maxAgeMs: Long = TempMediaCachePruner.DEFAULT_MAX_AGE_MS,
    ): Int {
        val photosDir = File(context.filesDir, "photos")
        return TempMediaCachePruner.pruneDirectory(
            directory = photosDir,
            maxFiles = maxFiles,
            maxAgeMs = maxAgeMs,
            prefixFilter = STICKER_FILE_PREFIX,
            protectedPaths = TempMediaCachePruner.canonicalPathsForUris(retainedUris),
        )
    }

    fun deleteUnreferencedSticker(
        uriString: String?,
        retainedUris: Set<String> = emptySet(),
    ): Boolean {
        val target = TempMediaCachePruner.resolveLocalFile(uriString) ?: return false
        if (!target.name.startsWith(STICKER_FILE_PREFIX)) return false
        val photosRoot = runCatching { File(context.filesDir, "photos").canonicalFile }.getOrNull() ?: return false
        val canonicalTarget = runCatching { target.canonicalFile }.getOrNull() ?: return false
        if (canonicalTarget.parentFile != photosRoot) return false
        if (canonicalTarget.canonicalPath in TempMediaCachePruner.canonicalPathsForUris(retainedUris)) return false
        return runCatching { canonicalTarget.delete() }.getOrDefault(false)
    }

    private fun decodeWorkingBitmap(
        sourceUriString: String,
        maxLongEdgePx: Int,
    ): Bitmap? {
        val upright =
            AndroidBitmapLoader.decodeDownsampledUpright(
                context = context,
                sourceUriString = sourceUriString,
                maxLongEdgePx = maxLongEdgePx,
                preferredConfig = Bitmap.Config.ARGB_8888,
            ) ?: return null
        val target =
            AndroidPhotoCompressor.computeTargetDimensions(
                width = upright.width,
                height = upright.height,
                maxLongEdgePx = maxLongEdgePx,
            )
        val scaled =
            if (target.width != upright.width || target.height != upright.height) {
                Bitmap.createScaledBitmap(upright, target.width, target.height, true).also {
                    if (it !== upright) upright.recycle()
                }
            } else {
                upright
            }
        return if (scaled.config == Bitmap.Config.ARGB_8888) {
            scaled
        } else {
            scaled.copy(Bitmap.Config.ARGB_8888, false).also { scaled.recycle() }
        }
    }

    fun asObjectCutoutPort(): ObjectCutoutPort =
        object : ObjectCutoutPort {
            override suspend fun segmentToSticker(
                sourcePhotoUri: String,
                tapNormalizedX: Float,
                tapNormalizedY: Float,
                batterySaver: Boolean,
            ): ObjectStickerResult {
                val res =
                    this@AndroidMagicTouchStickerProcessor.segmentToSticker(
                        sourceUriString = sourcePhotoUri,
                        tapNormalizedX = tapNormalizedX,
                        tapNormalizedY = tapNormalizedY,
                        batterySaver = batterySaver,
                    )
                return ObjectStickerResult(
                    stickerUri = res.stickerUri,
                    usedOnDeviceSegmenter = res.usedMagicTouch,
                    foregroundCoverage = res.foregroundCoverage,
                )
            }
        }

    override fun close() {
        synchronized(mlKitLock) {
            runCatching { mlKitSegmenter?.close() }
            mlKitSegmenter = null
        }
        synchronized(segmenterLock) {
            runCatching { segmenter?.close() }
            segmenter = null
        }
    }

    companion object {
        private const val TAG = "WordwayMagicTouch"
        const val MAGIC_TOUCH_ASSET_PATH = "magic_touch.tflite"
        private const val STICKER_FILE_PREFIX = "sticker-obj-"
        private const val ML_KIT_TIMEOUT_SECONDS = 4L
        private const val MAX_ORPHAN_STICKER_FILES = 40
        private const val MAGIC_TOUCH_INPUT_MAX_EDGE_PX = 512
        private const val STICKER_OUTPUT_SIZE_PX = 512
        private const val STICKER_OUTPUT_BATTERY_SAVER_PX = 384
    }
}
