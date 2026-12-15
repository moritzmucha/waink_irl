package com.waink.irl.data.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.data.preferences.LatencyProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Client-side image preprocessing with on-device vehicle localization and full-resolution cropping:
 *
 * 1. Normalizes EXIF rotation and decodes a high-resolution working image (up to 2400px).
 * 2. Saves a full uncropped display copy (up to 1600px) for the HUD backdrop & Garage.
 * 3. Runs [LocalVehicleDetector] on-device (~15-35ms) to locate the primary motorized vehicle.
 * 4. If detected, crops directly from the high-resolution image (+12% padding) and encodes as lossy WebP:
 *    - In [LatencyProfile.ACCURATE]: retains up to 2048px on the longest edge (WebP quality 78).
 *    - In [LatencyProfile.FAST]: retains up to 1024px on the longest edge (WebP quality 74).
 * 5. If no local box is found, falls back to the full uncropped image capped at 1024px (WebP).
 */
object ImagePreprocessor {

    private const val MAX_SOURCE_EDGE_PX = 2400
    private const val MAX_STORAGE_EDGE_PX = 1600
    private const val STORAGE_JPEG_QUALITY = 88

    data class PreparedCapture(
        val frame: CapturedFrame,
        val savedPhotoPath: String
    )

    suspend fun prepareFromFile(
        context: Context,
        sourceFile: File,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null
    ): PreparedCapture = withContext(Dispatchers.IO) {
        val orientation = runCatching {
            ExifInterface(sourceFile.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val decoded = decodeSampledBitmapFromFile(sourceFile, MAX_SOURCE_EDGE_PX)
            ?: error("Unable to decode captured photo.")
        val upright = applyExifOrientation(decoded, orientation)
        try {
            persistAndCropForInference(context, upright, latencyProfile, localDetector)
        } finally {
            if (upright !== decoded) decoded.recycle()
            upright.recycle()
        }
    }

    suspend fun prepareFromUri(
        context: Context,
        uri: Uri,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null
    ): PreparedCapture = withContext(Dispatchers.IO) {
        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val decoded = decodeSampledBitmapFromUri(context, uri, MAX_SOURCE_EDGE_PX)
            ?: error("Unable to decode selected image.")
        val upright = applyExifOrientation(decoded, orientation)
        try {
            persistAndCropForInference(context, upright, latencyProfile, localDetector)
        } finally {
            if (upright !== decoded) decoded.recycle()
            upright.recycle()
        }
    }

    suspend fun loadFrameFromSavedPath(
        savedPhotoPath: String,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null
    ): CapturedFrame =
        withContext(Dispatchers.IO) {
            val file = File(savedPhotoPath)
            val decoded = decodeSampledBitmapFromFile(file, MAX_SOURCE_EDGE_PX)
                ?: error("Saved photo no longer exists.")
            try {
                buildInferenceFrame(decoded, latencyProfile, localDetector)
            } finally {
                decoded.recycle()
            }
        }

    /**
     * Crops and WebP-encodes a detected vehicle directly from an in-memory upright live bitmap
     * (zero disk I/O), preserving the normalized box for the HUD overlay.
     */
    fun encodeCropFromBitmap(
        uprightBitmap: Bitmap,
        selection: LocalCropSelection,
        latencyProfile: LatencyProfile
    ): CapturedFrame {
        val r = selection.cropRect
        val safeLeft = r.left.coerceIn(0, (uprightBitmap.width - 1).coerceAtLeast(0))
        val safeTop = r.top.coerceIn(0, (uprightBitmap.height - 1).coerceAtLeast(0))
        val safeW = r.width.coerceIn(1, uprightBitmap.width - safeLeft)
        val safeH = r.height.coerceIn(1, uprightBitmap.height - safeTop)

        val cropped = Bitmap.createBitmap(uprightBitmap, safeLeft, safeTop, safeW, safeH)
        val resized = scaleDownIfNeeded(cropped, latencyProfile.maxCroppedInferenceEdgePx)
        if (resized !== cropped) cropped.recycle()

        return try {
            val baos = ByteArrayOutputStream()
            resized.compress(lossyWebpFormat(), latencyProfile.inferenceWebpQuality, baos)
            CapturedFrame(
                imageBytes = baos.toByteArray(),
                width = resized.width,
                height = resized.height,
                mimeType = "image/webp",
                localBoundingBox = selection.normalizedVehicleBox,
                wasLocallyCropped = true
            )
        } finally {
            resized.recycle()
        }
    }

    /**
     * Persists an upright display copy (<= 1600px JPEG with explicit EXIF NORMAL tag) to internal
     * sightings storage, returning the new file path.
     */
    suspend fun saveDisplayBitmap(
        context: Context,
        uprightBitmap: Bitmap
    ): String = withContext(Dispatchers.IO) {
        val storageBitmap = scaleDownIfNeeded(uprightBitmap, MAX_STORAGE_EDGE_PX)
        val sightingsDir = File(context.filesDir, "sightings").apply { mkdirs() }
        val targetFile = File(sightingsDir, "sighting_${System.currentTimeMillis()}_${System.nanoTime() % 10_000}.jpg")

        try {
            FileOutputStream(targetFile).use { out ->
                storageBitmap.compress(Bitmap.CompressFormat.JPEG, STORAGE_JPEG_QUALITY, out)
            }
            runCatching {
                ExifInterface(targetFile.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                    saveAttributes()
                }
            }
        } finally {
            if (storageBitmap !== uprightBitmap) storageBitmap.recycle()
        }

        targetFile.absolutePath
    }

    private fun persistAndCropForInference(
        context: Context,
        uprightBitmap: Bitmap,
        latencyProfile: LatencyProfile,
        localDetector: LocalVehicleDetector?
    ): PreparedCapture {
        // Save full uncropped photo for HUD display & Garage
        val storageBitmap = scaleDownIfNeeded(uprightBitmap, MAX_STORAGE_EDGE_PX)
        val sightingsDir = File(context.filesDir, "sightings").apply { mkdirs() }
        val targetFile = File(sightingsDir, "sighting_${System.currentTimeMillis()}.jpg")

        FileOutputStream(targetFile).use { out ->
            storageBitmap.compress(Bitmap.CompressFormat.JPEG, STORAGE_JPEG_QUALITY, out)
        }
        runCatching {
            ExifInterface(targetFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                saveAttributes()
            }
        }
        if (storageBitmap !== uprightBitmap) storageBitmap.recycle()

        // Crop directly from high-res uprightBitmap so distant vehicles keep maximum sharpness
        val frame = buildInferenceFrame(uprightBitmap, latencyProfile, localDetector)

        return PreparedCapture(
            frame = frame,
            savedPhotoPath = targetFile.absolutePath
        )
    }

    private fun buildInferenceFrame(
        uprightBitmap: Bitmap,
        latencyProfile: LatencyProfile,
        localDetector: LocalVehicleDetector?
    ): CapturedFrame {
        val detection = localDetector?.detectPrimaryVehicle(uprightBitmap)

        val workingBitmap: Bitmap
        val wasCropped: Boolean
        if (detection != null) {
            val r = detection.cropRect
            val cropped = Bitmap.createBitmap(uprightBitmap, r.left, r.top, r.width, r.height)
            val resized = scaleDownIfNeeded(cropped, latencyProfile.maxCroppedInferenceEdgePx)
            if (resized !== cropped) cropped.recycle()
            workingBitmap = resized
            wasCropped = true
        } else {
            // Fallback: no local box found -> send full photo downscaled to fallback cap
            workingBitmap = scaleDownIfNeeded(uprightBitmap, latencyProfile.maxFallbackInferenceEdgePx)
            wasCropped = false
        }

        val baos = ByteArrayOutputStream()
        workingBitmap.compress(lossyWebpFormat(), latencyProfile.inferenceWebpQuality, baos)
        val frame = CapturedFrame(
            imageBytes = baos.toByteArray(),
            width = workingBitmap.width,
            height = workingBitmap.height,
            mimeType = "image/webp",
            localBoundingBox = detection?.normalizedVehicleBox,
            wasLocallyCropped = wasCropped
        )
        if (workingBitmap !== uprightBitmap) workingBitmap.recycle()
        return frame
    }

    @Suppress("DEPRECATION")
    private fun lossyWebpFormat(): Bitmap.CompressFormat =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.WEBP
        }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest.toFloat()
        val newWidth = max(1, (bitmap.width * scale).roundToInt())
        val newHeight = max(1, (bitmap.height * scale).roundToInt())
        return Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    }

    private fun decodeSampledBitmapFromFile(file: File, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
    }

    private fun decodeSampledBitmapFromUri(context: Context, uri: Uri, maxEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, maxEdge)
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, maxEdge: Int): Int {
        var inSampleSize = 1
        val longest = max(width, height)
        if (longest <= 0) return 1
        while ((longest / (inSampleSize * 2)) >= maxEdge) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }
}
