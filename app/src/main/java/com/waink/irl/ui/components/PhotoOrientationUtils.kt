package com.waink.irl.ui.components

import android.view.OrientationEventListener
import android.view.Surface
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.domain.model.NormalizedBoundingBox
import com.waink.irl.domain.model.VehicleRecognitionResult

data class ImageProjection(
    val renderedWidth: Float,
    val renderedHeight: Float,
    val offsetX: Float,
    val offsetY: Float
)

/**
 * Converts physical accelerometer orientation degrees (from [OrientationEventListener])
 * into the matching CameraX `ImageCapture` target [Surface] rotation constant.
 *
 * Returns `null` when the phone is laid flat ([OrientationEventListener.ORIENTATION_UNKNOWN]).
 */
fun deviceOrientationDegreesToSurfaceRotation(degrees: Int): Int? {
    if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN || degrees < 0) return null
    val normalized = ((degrees % 360) + 360) % 360
    return when (normalized) {
        in 45..134 -> Surface.ROTATION_270
        in 135..224 -> Surface.ROTATION_180
        in 225..314 -> Surface.ROTATION_90
        else -> Surface.ROTATION_0
    }
}

fun surfaceRotationToDegrees(surfaceRotation: Int): Int = when (surfaceRotation) {
    Surface.ROTATION_90 -> 90
    Surface.ROTATION_180 -> 180
    Surface.ROTATION_270 -> 270
    else -> 0
}

/**
 * Clockwise degrees required to rotate a preview-aligned bitmap (at [displayRotation]) into
 * a physically upright bitmap (at [physicalTargetRotation]).
 *
 * Because `Surface.ROTATION_*` measures counter-clockwise device rotation, increasing physical
 * CCW rotation by +90° (e.g. turning the phone counter-clockwise into standard landscape) means
 * the portrait preview has sky on its RIGHT edge and must be rotated 270° CW (-90°) to stand upright.
 */
fun relativePhysicalRotationDegrees(displayRotation: Int, physicalTargetRotation: Int): Int {
    val displayDeg = surfaceRotationToDegrees(displayRotation)
    val physicalDeg = surfaceRotationToDegrees(physicalTargetRotation)
    return ((displayDeg - physicalDeg) % 360 + 360) % 360
}

/**
 * Rotates a `[0..1000]` normalized point `(x, y)` clockwise by `0`, `90`, `180`, or `270` degrees.
 */
fun rotateNormalizedPoint(x: Int, y: Int, clockwiseDegrees: Int): Pair<Int, Int> {
    val cx = x.coerceIn(0, 1000)
    val cy = y.coerceIn(0, 1000)
    val norm = ((clockwiseDegrees % 360) + 360) % 360
    return when (norm) {
        90 -> (1000 - cy).coerceIn(0, 1000) to cx
        180 -> (1000 - cx).coerceIn(0, 1000) to (1000 - cy).coerceIn(0, 1000)
        270 -> cy to (1000 - cx).coerceIn(0, 1000)
        else -> cx to cy
    }
}

/**
 * Rotates a `[0..1000]` normalized bounding box clockwise by `0`, `90`, `180`, or `270` degrees.
 */
fun rotateNormalizedBox(box: NormalizedBoundingBox, clockwiseDegrees: Int): NormalizedBoundingBox {
    val norm = ((clockwiseDegrees % 360) + 360) % 360
    return when (norm) {
        90 -> NormalizedBoundingBox(
            ymin = box.xmin.coerceIn(0, 1000),
            xmin = (1000 - box.ymax).coerceIn(0, 1000),
            ymax = box.xmax.coerceIn(0, 1000),
            xmax = (1000 - box.ymin).coerceIn(0, 1000)
        )
        180 -> NormalizedBoundingBox(
            ymin = (1000 - box.ymax).coerceIn(0, 1000),
            xmin = (1000 - box.xmax).coerceIn(0, 1000),
            ymax = (1000 - box.ymin).coerceIn(0, 1000),
            xmax = (1000 - box.xmin).coerceIn(0, 1000)
        )
        270 -> NormalizedBoundingBox(
            ymin = (1000 - box.xmax).coerceIn(0, 1000),
            xmin = box.ymin.coerceIn(0, 1000),
            ymax = (1000 - box.xmin).coerceIn(0, 1000),
            xmax = box.ymax.coerceIn(0, 1000)
        )
        else -> box
    }
}

/**
 * Formats the compact live reticle banner title: a single build year + make/model (no price).
 */
fun formatLiveBannerTitle(result: VehicleRecognitionResult): String {
    val singleYear = when {
        result.modelYearMin != null && result.modelYearMax != null ->
            ((result.modelYearMin + result.modelYearMax) / 2).toString()
        result.modelYearMax != null -> result.modelYearMax.toString()
        result.modelYearMin != null -> result.modelYearMin.toString()
        else -> null
    }
    val vehicleTitle = listOf(result.make, result.fullModelTitle)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .trim()
    return listOfNotNull(singleYear, vehicleTitle.takeIf { it.isNotEmpty() })
        .joinToString(" ")
        .uppercase()
}

/**
 * Computes the upright display aspect ratio (width / height) of an image given its raw decoded
 * pixel dimensions and EXIF orientation tag.
 */
fun exifAdjustedAspectRatio(
    rawWidth: Int,
    rawHeight: Int,
    exifOrientation: Int
): Float? {
    if (rawWidth <= 0 || rawHeight <= 0) return null
    val swapsAxes = exifOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        exifOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        exifOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        exifOrientation == ExifInterface.ORIENTATION_TRANSVERSE
    val uprightW = if (swapsAxes) rawHeight else rawWidth
    val uprightH = if (swapsAxes) rawWidth else rawHeight
    return uprightW.toFloat() / uprightH.toFloat()
}

/**
 * Uses `ContentScale.Fit` when the photo's upright orientation opposes the screen's current
 * display orientation (e.g., a landscape photo viewed on a portrait-locked display) so the
 * entire vehicle stays visible instead of cropping off both ends. Uses full-bleed `Crop`
 * when photo and display orientations match.
 */
fun shouldFitPhotoToViewport(
    imageAspectRatio: Float?,
    containerWidth: Float,
    containerHeight: Float
): Boolean {
    if (imageAspectRatio == null || imageAspectRatio <= 0f) return false
    if (containerWidth <= 0f || containerHeight <= 0f) return false
    val containerRatio = containerWidth / containerHeight
    val photoIsLandscape = imageAspectRatio > 1f
    val photoIsPortrait = imageAspectRatio < 1f
    val containerIsLandscape = containerRatio > 1f
    val containerIsPortrait = containerRatio < 1f
    return (photoIsLandscape && containerIsPortrait) || (photoIsPortrait && containerIsLandscape)
}

/**
 * Computes the rendered image rectangle inside a container for either `ContentScale.Fit`
 * or `ContentScale.Crop`, allowing overlays (like the lock-on reticle) to align pixel-for-pixel.
 */
fun computeImageProjection(
    imageAspectRatio: Float?,
    containerWidth: Float,
    containerHeight: Float,
    useFit: Boolean
): ImageProjection {
    if (imageAspectRatio == null || imageAspectRatio <= 0f || containerWidth <= 0f || containerHeight <= 0f) {
        return ImageProjection(
            renderedWidth = containerWidth,
            renderedHeight = containerHeight,
            offsetX = 0f,
            offsetY = 0f
        )
    }

    val containerRatio = containerWidth / containerHeight
    val fitWidth = if (useFit) {
        imageAspectRatio > containerRatio
    } else {
        imageAspectRatio <= containerRatio
    }

    return if (fitWidth) {
        val renderedW = containerWidth
        val renderedH = renderedW / imageAspectRatio
        ImageProjection(
            renderedWidth = renderedW,
            renderedHeight = renderedH,
            offsetX = 0f,
            offsetY = (containerHeight - renderedH) / 2f
        )
    } else {
        val renderedH = containerHeight
        val renderedW = renderedH * imageAspectRatio
        ImageProjection(
            renderedWidth = renderedW,
            renderedHeight = renderedH,
            offsetX = (containerWidth - renderedW) / 2f,
            offsetY = 0f
        )
    }
}
