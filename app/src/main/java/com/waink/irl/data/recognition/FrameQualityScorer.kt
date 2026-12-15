package com.waink.irl.data.recognition

import android.graphics.Bitmap
import com.waink.irl.domain.model.NormalizedBoundingBox
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight (~1-2ms) on-device frame quality scorer combining:
 * 1. **Sharpness** (Laplacian variance over a subsampled luma grid inside the vehicle crop,
 *    mapped through a smooth non-saturating curve `v / (v + K)` so motion-blurred, soft,
 *    and razor-sharp frames remain clearly separated).
 * 2. **Stability** (penalizes frames captured during fast camera shake / panning).
 * 3. **Framing** (penalizes edge-clipped vehicles, rewards centeredness and balanced fill).
 * 4. **Detector confidence**.
 */
object FrameQualityScorer {

    private const val SAMPLE_GRID_MAX = 96
    private const val SHARPNESS_STDDEV_HALF_SATURATION = 80f

    fun scoreFrame(
        bitmap: Bitmap,
        selection: LocalCropSelection,
        frameMotionDelta: Float = 0f
    ): Float {
        val sharpness = computeCropSharpness(bitmap, selection.cropRect)
        val framing = scoreFraming(selection.normalizedVehicleBox)
        return compositeScore(
            sharpness = sharpness,
            framing = framing,
            detectorScore = selection.score,
            frameMotionDelta = frameMotionDelta
        )
    }

    fun compositeScore(
        sharpness: Float,
        framing: Float,
        detectorScore: Float,
        frameMotionDelta: Float = 0f
    ): Float {
        val s = sharpness.coerceIn(0f, 1f)
        val f = framing.coerceIn(0f, 1f)
        val d = detectorScore.coerceIn(0f, 1f)
        val stabilityFactor = (1f - (frameMotionDelta.coerceAtLeast(0f) / 0.18f)).coerceIn(0.25f, 1f)
        val raw = (0.65f * s) + (0.25f * f) + (0.10f * d)
        return (raw * stabilityFactor).coerceIn(0f, 1f)
    }

    /**
     * Scores framing quality in `[0f, 1f]`:
     * - Penalizes boxes clipped against frame borders.
     * - Rewards vehicles centered near the viewfinder crosshair `(0.50, 0.47)`.
     * - Rewards a clean fill ratio (neither a tiny distant speck nor overflowing the frame).
     */
    fun scoreFraming(box: NormalizedBoundingBox): Float {
        val w = (box.xmax - box.xmin).coerceAtLeast(1) / 1000f
        val h = (box.ymax - box.ymin).coerceAtLeast(1) / 1000f
        val area = (w * h).coerceIn(0f, 1f)

        val cx = (box.xmin + box.xmax) / 2000f
        val cy = (box.ymin + box.ymax) / 2000f
        val centerDist = hypot((cx - 0.50f).toDouble(), (cy - 0.47f).toDouble()).toFloat()
        val centerScore = (1f - (centerDist / 0.55f)).coerceIn(0f, 1f)

        val sizeScore = when {
            area < 0.03f -> (area / 0.03f).coerceIn(0f, 1f) * 0.5f
            area <= 0.55f -> 0.5f + 0.5f * ((area - 0.03f) / 0.52f).coerceIn(0f, 1f)
            else -> (1f - ((area - 0.55f) / 0.45f) * 0.4f).coerceIn(0.4f, 1f)
        }

        val clippedEdges = listOf(
            box.xmin <= 18,
            box.xmax >= 982,
            box.ymin <= 18,
            box.ymax >= 982
        ).count { it }
        val clipFactor = when (clippedEdges) {
            0 -> 1.0f
            1 -> 0.72f
            2 -> 0.45f
            else -> 0.25f
        }

        return ((0.55f * centerScore + 0.45f * sizeScore) * clipFactor).coerceIn(0f, 1f)
    }

    /**
     * Computes normalized Laplacian variance sharpness (`[0f, 1f)`) on a subsampled luma grid
     * inside [cropRect] without allocating a full cropped bitmap.
     */
    fun computeCropSharpness(bitmap: Bitmap, cropRect: CropRect): Float {
        val left = cropRect.left.coerceIn(0, (bitmap.width - 1).coerceAtLeast(0))
        val top = cropRect.top.coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
        val width = cropRect.width.coerceIn(1, bitmap.width - left)
        val height = cropRect.height.coerceIn(1, bitmap.height - top)

        val stepX = max(1, width / SAMPLE_GRID_MAX)
        val stepY = max(1, height / SAMPLE_GRID_MAX)
        val cols = width / stepX
        val rows = height / stepY
        if (cols < 3 || rows < 3) return 0f

        val luma = FloatArray(cols * rows)
        val rowPixels = IntArray(width)
        for (r in 0 until rows) {
            val y = min(bitmap.height - 1, top + r * stepY)
            bitmap.getPixels(rowPixels, 0, width, left, y, width, 1)
            val rowOffset = r * cols
            for (c in 0 until cols) {
                val px = rowPixels[min(width - 1, c * stepX)]
                val red = (px shr 16) and 0xFF
                val green = (px shr 8) and 0xFF
                val blue = px and 0xFF
                luma[rowOffset + c] = 0.299f * red + 0.587f * green + 0.114f * blue
            }
        }

        return computeLaplacianSharpness(luma, cols, rows)
    }

    internal fun computeLaplacianSharpness(luma: FloatArray, cols: Int, rows: Int): Float {
        if (cols < 3 || rows < 3 || luma.size < cols * rows) return 0f
        var sum = 0.0
        var sumSq = 0.0
        var count = 0

        for (r in 1 until rows - 1) {
            val rowOffset = r * cols
            for (c in 1 until cols - 1) {
                val center = luma[rowOffset + c]
                val lap = (4f * center) -
                    luma[rowOffset + c - 1] -
                    luma[rowOffset + c + 1] -
                    luma[rowOffset - cols + c] -
                    luma[rowOffset + cols + c]
                val v = lap.toDouble()
                sum += v
                sumSq += v * v
                count++
            }
        }
        if (count == 0) return 0f
        val mean = sum / count
        val variance = max(0.0, (sumSq / count) - (mean * mean))
        val stdDev = sqrt(variance).toFloat()
        return (stdDev / (stdDev + SHARPNESS_STDDEV_HALF_SATURATION)).coerceIn(0f, 1f)
    }
}
