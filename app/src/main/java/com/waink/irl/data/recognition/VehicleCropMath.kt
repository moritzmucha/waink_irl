package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import kotlin.math.hypot
import kotlin.math.roundToInt

data class LocalVehicleCandidate(
    val label: String,
    val score: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class CropRect(
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int
)

data class LocalCropSelection(
    val cropRect: CropRect,
    val normalizedVehicleBox: NormalizedBoundingBox,
    val label: String,
    val score: Float
)

/**
 * Pure-Kotlin target selection and padded crop projection for on-device vehicle detection.
 */
object VehicleCropMath {

    /** Motorized COCO vehicle categories (excludes bicycles). */
    val ALLOWED_MOTORIZED_LABELS: Set<String> = setOf(
        "car",
        "motorcycle",
        "truck",
        "bus",
        "airplane",
        "boat",
        "train"
    )

    private const val MIN_SCORE = 0.25f
    private const val DEFAULT_PADDING_FRACTION = 0.12f
    private const val VIEWFINDER_CENTER_X = 0.50f
    private const val VIEWFINDER_CENTER_Y = 0.47f

    fun projectAllVehicleCrops(
        candidates: List<LocalVehicleCandidate>,
        detectWidth: Int,
        detectHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        paddingFraction: Float = DEFAULT_PADDING_FRACTION
    ): List<LocalCropSelection> {
        if (detectWidth <= 0 || detectHeight <= 0 || targetWidth <= 0 || targetHeight <= 0) {
            return emptyList()
        }

        val scaleX = targetWidth.toFloat() / detectWidth.toFloat()
        val scaleY = targetHeight.toFloat() / detectHeight.toFloat()

        return candidates
            .filter { candidate ->
                candidate.label.lowercase() in ALLOWED_MOTORIZED_LABELS &&
                    candidate.score >= MIN_SCORE &&
                    candidate.right > candidate.left &&
                    candidate.bottom > candidate.top
            }
            .sortedBy { candidate ->
                val normLeft = (candidate.left / detectWidth).coerceIn(0f, 1f)
                val normTop = (candidate.top / detectHeight).coerceIn(0f, 1f)
                val normRight = (candidate.right / detectWidth).coerceIn(0f, 1f)
                val normBottom = (candidate.bottom / detectHeight).coerceIn(0f, 1f)
                val cx = (normLeft + normRight) / 2f
                val cy = (normTop + normBottom) / 2f
                hypot(
                    (cx - VIEWFINDER_CENTER_X).toDouble(),
                    (cy - VIEWFINDER_CENTER_Y).toDouble()
                )
            }
            .mapNotNull { candidate ->
                val rawLeft = (candidate.left * scaleX).coerceIn(0f, targetWidth.toFloat())
                val rawTop = (candidate.top * scaleY).coerceIn(0f, targetHeight.toFloat())
                val rawRight = (candidate.right * scaleX).coerceIn(rawLeft, targetWidth.toFloat())
                val rawBottom = (candidate.bottom * scaleY).coerceIn(rawTop, targetHeight.toFloat())

                val rawW = rawRight - rawLeft
                val rawH = rawBottom - rawTop
                if (rawW < 16f || rawH < 16f) return@mapNotNull null

                val padX = rawW * paddingFraction
                val padY = rawH * paddingFraction

                val cropLeft = (rawLeft - padX).roundToInt().coerceIn(0, targetWidth - 1)
                val cropTop = (rawTop - padY).roundToInt().coerceIn(0, targetHeight - 1)
                val cropRight = (rawRight + padX).roundToInt().coerceIn(cropLeft + 1, targetWidth)
                val cropBottom = (rawBottom + padY).roundToInt().coerceIn(cropTop + 1, targetHeight)

                // Reflect the exact padded crop uploaded to the vision model so the HUD reticle is WYSIWYG.
                val normalizedBox = NormalizedBoundingBox(
                    ymin = ((cropTop.toFloat() / targetHeight) * 1000f).roundToInt().coerceIn(0, 1000),
                    xmin = ((cropLeft.toFloat() / targetWidth) * 1000f).roundToInt().coerceIn(0, 1000),
                    ymax = ((cropBottom.toFloat() / targetHeight) * 1000f).roundToInt().coerceIn(0, 1000),
                    xmax = ((cropRight.toFloat() / targetWidth) * 1000f).roundToInt().coerceIn(0, 1000)
                )
                if (!normalizedBox.isValid()) return@mapNotNull null

                LocalCropSelection(
                    cropRect = CropRect(
                        left = cropLeft,
                        top = cropTop,
                        width = cropRight - cropLeft,
                        height = cropBottom - cropTop
                    ),
                    normalizedVehicleBox = normalizedBox,
                    label = candidate.label.lowercase(),
                    score = candidate.score
                )
            }
    }

    fun selectBestVehicleCrop(
        candidates: List<LocalVehicleCandidate>,
        detectWidth: Int,
        detectHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        paddingFraction: Float = DEFAULT_PADDING_FRACTION
    ): LocalCropSelection? = projectAllVehicleCrops(
        candidates = candidates,
        detectWidth = detectWidth,
        detectHeight = detectHeight,
        targetWidth = targetWidth,
        targetHeight = targetHeight,
        paddingFraction = paddingFraction
    ).firstOrNull()
}
