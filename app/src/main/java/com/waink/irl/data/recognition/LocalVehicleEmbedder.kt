package com.waink.irl.data.recognition

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageembedder.ImageEmbedder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-demand visual appearance embedder powered by MediaPipe Tasks Vision (`MobileNetV3-Small`).
 *
 * Used strictly at high-risk identity boundaries (Pass 1 anchor capture, post-occlusion track
 * re-attachment, and pre-Pass-2 refinement) rather than every frame, keeping live preview at
 * full framerate while preventing one vehicle's refinement pass from overwriting another.
 */
class LocalVehicleEmbedder(private val context: Context) {

    @Volatile
    private var embedder: ImageEmbedder? = null
    private val initLock = Any()

    suspend fun warmUp() = withContext(Dispatchers.IO) {
        getOrCreateEmbedder()
    }

    /**
     * Computes an L2-normalized visual embedding vector for the vehicle crop inside [fullBitmap].
     * Never recycles [fullBitmap]. Returns `null` if the embedder is unavailable or cropping fails.
     */
    fun computeCropEmbedding(fullBitmap: Bitmap, cropRect: CropRect): FloatArray? {
        if (fullBitmap.isRecycled || fullBitmap.width < 2 || fullBitmap.height < 2) return null
        val activeEmbedder = getOrCreateEmbedder() ?: return null

        val left = cropRect.left.coerceIn(0, fullBitmap.width - 1)
        val top = cropRect.top.coerceIn(0, fullBitmap.height - 1)
        val width = cropRect.width.coerceIn(1, fullBitmap.width - left)
        val height = cropRect.height.coerceIn(1, fullBitmap.height - top)
        if (width < 8 || height < 8) return null

        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        var argb: Bitmap? = null
        return try {
            cropped = Bitmap.createBitmap(fullBitmap, left, top, width, height)
            val longest = max(cropped.width, cropped.height)
            scaled = if (longest > MAX_EMBED_EDGE_PX) {
                val scale = MAX_EMBED_EDGE_PX.toFloat() / longest.toFloat()
                val w = max(1, (cropped.width * scale).roundToInt())
                val h = max(1, (cropped.height * scale).roundToInt())
                Bitmap.createScaledBitmap(cropped, w, h, true)
            } else {
                cropped
            }
            argb = if (scaled.config == Bitmap.Config.ARGB_8888) {
                scaled
            } else {
                scaled.copy(Bitmap.Config.ARGB_8888, false)
            }
            val mpImage = BitmapImageBuilder(argb).build()
            val result = activeEmbedder.embed(mpImage)
            val vector = result.embeddingResult().embeddings().firstOrNull()?.floatEmbedding()
            if (vector != null && vector.isNotEmpty()) vector.copyOf() else null
        } catch (_: Exception) {
            null
        } finally {
            if (argb != null && argb !== scaled && argb !== cropped && !argb.isRecycled) {
                argb.recycle()
            }
            if (scaled != null && scaled !== cropped && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (cropped != null && !cropped.isRecycled) {
                cropped.recycle()
            }
        }
    }

    private fun getOrCreateEmbedder(): ImageEmbedder? {
        embedder?.let { return it }
        synchronized(initLock) {
            embedder?.let { return it }
            return runCatching {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET_PATH)
                    .build()
                val options = ImageEmbedder.ImageEmbedderOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.IMAGE)
                    .setL2Normalize(true)
                    .setQuantize(false)
                    .build()
                ImageEmbedder.createFromOptions(context.applicationContext, options)
            }.getOrNull().also { embedder = it }
        }
    }

    companion object {
        private const val MODEL_ASSET_PATH = "mobilenet_v3_small.tflite"
        private const val MAX_EMBED_EDGE_PX = 256

        /** Stricter similarity gate when re-attaching after an occlusion/shake gap. */
        const val POST_OCCLUSION_SIMILARITY_THRESHOLD = 0.50f

        /** Permissive similarity gate for continuous walkaround angle refinement. */
        const val ANGLE_REFINEMENT_SIMILARITY_THRESHOLD = 0.42f

        /**
         * Pure-Kotlin cosine similarity in `[-1f, 1f]` (safe for both L2-normalized and raw vectors).
         */
        fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
            if (a.isEmpty() || a.size != b.size) return 0f
            var dot = 0.0
            var normA = 0.0
            var normB = 0.0
            for (i in a.indices) {
                val av = a[i].toDouble()
                val bv = b[i].toDouble()
                dot += av * bv
                normA += av * av
                normB += bv * bv
            }
            val denom = sqrt(normA) * sqrt(normB)
            if (denom <= 1e-12) return 0f
            return (dot / denom).toFloat().coerceIn(-1f, 1f)
        }

        fun isSameVehicle(
            anchor: FloatArray,
            candidate: FloatArray,
            threshold: Float = POST_OCCLUSION_SIMILARITY_THRESHOLD
        ): Boolean = cosineSimilarity(anchor, candidate) >= threshold
    }
}
