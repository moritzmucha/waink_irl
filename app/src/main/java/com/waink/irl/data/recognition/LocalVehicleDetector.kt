package com.waink.irl.data.recognition

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * On-device motorized vehicle detector powered by MediaPipe Tasks Vision (EfficientDet-Lite0, COCO).
 *
 * Runs on a fast <=640px copy (~15-35ms on modern Android hardware) and projects the winning
 * center-focused bounding box back onto the full-resolution source bitmap for crisp cropping.
 */
class LocalVehicleDetector(private val context: Context) {

    @Volatile
    private var detector: ObjectDetector? = null
    private val initLock = Any()

    suspend fun warmUp() = withContext(Dispatchers.IO) {
        getOrCreateDetector()
    }

    fun detectPrimaryVehicle(fullBitmap: Bitmap): LocalCropSelection? =
        detectAllVehicles(fullBitmap, maxDetectEdgePx = MAX_DETECT_EDGE_PX).firstOrNull()

    fun detectAllVehicles(
        fullBitmap: Bitmap,
        maxDetectEdgePx: Int = LIVE_DETECT_EDGE_PX
    ): List<LocalCropSelection> {
        val activeDetector = getOrCreateDetector() ?: return emptyList()

        val longest = max(fullBitmap.width, fullBitmap.height)
        val detectBitmap = if (longest > maxDetectEdgePx) {
            val scale = maxDetectEdgePx.toFloat() / longest.toFloat()
            val w = max(1, (fullBitmap.width * scale).roundToInt())
            val h = max(1, (fullBitmap.height * scale).roundToInt())
            Bitmap.createScaledBitmap(fullBitmap, w, h, true)
        } else {
            fullBitmap
        }

        // MediaPipe requires ARGB_8888 software bitmap
        val argbBitmap = if (detectBitmap.config == Bitmap.Config.ARGB_8888) {
            detectBitmap
        } else {
            detectBitmap.copy(Bitmap.Config.ARGB_8888, false)
        }

        return try {
            val mpImage = BitmapImageBuilder(argbBitmap).build()
            val result = activeDetector.detect(mpImage)
            val candidates = result.detections().mapNotNull { detection ->
                val topCategory = detection.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
                val box = detection.boundingBox()
                LocalVehicleCandidate(
                    label = topCategory.categoryName(),
                    score = topCategory.score(),
                    left = box.left,
                    top = box.top,
                    right = box.right,
                    bottom = box.bottom
                )
            }
            VehicleCropMath.projectAllVehicleCrops(
                candidates = candidates,
                detectWidth = argbBitmap.width,
                detectHeight = argbBitmap.height,
                targetWidth = fullBitmap.width,
                targetHeight = fullBitmap.height
            )
        } catch (_: Exception) {
            emptyList()
        } finally {
            if (argbBitmap !== detectBitmap && argbBitmap !== fullBitmap) argbBitmap.recycle()
            if (detectBitmap !== fullBitmap) detectBitmap.recycle()
        }
    }

    private fun getOrCreateDetector(): ObjectDetector? {
        detector?.let { return it }
        synchronized(initLock) {
            detector?.let { return it }
            return runCatching {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET_PATH)
                    .build()
                val options = ObjectDetector.ObjectDetectorOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.IMAGE)
                    .setMaxResults(8)
                    .setScoreThreshold(0.25f)
                    .setCategoryAllowlist(VehicleCropMath.ALLOWED_MOTORIZED_LABELS.toList())
                    .build()
                ObjectDetector.createFromOptions(context.applicationContext, options)
            }.getOrNull().also { detector = it }
        }
    }

    companion object {
        private const val MODEL_ASSET_PATH = "efficientdet_lite0.tflite"
        private const val MAX_DETECT_EDGE_PX = 640
        private const val LIVE_DETECT_EDGE_PX = 384
    }
}
