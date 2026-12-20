package com.waink.irl.data.recognition

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.data.location.GeoTag
import com.waink.irl.data.preferences.LatencyProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Optical & capture metadata written into saved sighting JPEGs so exported/stored frames carry
 * full camera-grade EXIF (matching what a stock Camera app records).
 */
data class ImageCaptureExifMetadata(
    val capturedAtEpochMs: Long = System.currentTimeMillis(),
    val focalLengthMm: Float? = null,
    val focalLength35mmEquiv: Int? = null,
    val fNumber: Float? = null,
    val exposureTimeNs: Long? = null,
    val isoSensitivity: Int? = null,
    val digitalZoomRatio: Float? = null,
    val geoTag: GeoTag? = null
)

/**
 * Client-side image preprocessing with on-device vehicle localization and full-resolution storage:
 *
 * 1. **Photo mode & JPEG gallery imports:** Preserves the untouched original full-resolution JPEG
 *    and all OEM camera EXIF directly in `filesDir/sightings/` (zero pixel recompression).
 * 2. **Live HUD frames & non-JPEG imports:** Saves full native resolution at JPEG quality 95 with
 *    complete EXIF metadata (timestamp + timezone offset, device make/model, focal length, aperture,
 *    exposure time, ISO, digital zoom, software tag, and orientation).
 * 3. **Cloud inference upload:** Runs [LocalVehicleDetector] on-device (~15-35ms) on an upright
 *    working copy and encodes a compact WebP crop (`+4%` padding per side):
 *    - [LatencyProfile.ACCURATE]: up to 2048px longest edge (WebP quality 78).
 *    - [LatencyProfile.FAST]: up to 1024px longest edge (WebP quality 74).
 */
object ImagePreprocessor {

    private const val MAX_SOURCE_EDGE_PX = 2400
    private const val STORAGE_JPEG_QUALITY = 95
    private const val APP_SOFTWARE_TAG = "WAiNK_irl"

    private val PRESERVED_EXIF_TAGS = listOf(
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME,
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_MAKE,
        ExifInterface.TAG_MODEL,
        ExifInterface.TAG_FOCAL_LENGTH,
        ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_F_NUMBER,
        ExifInterface.TAG_EXPOSURE_TIME,
        ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_DIGITAL_ZOOM_RATIO,
        ExifInterface.TAG_WHITE_BALANCE,
        ExifInterface.TAG_FLASH,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_DATESTAMP
    )

    data class PreparedCapture(
        val frame: CapturedFrame,
        val savedPhotoPath: String
    )

    suspend fun prepareFromFile(
        context: Context,
        sourceFile: File,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null,
        capturedAtEpochMs: Long = System.currentTimeMillis(),
        geoTag: GeoTag? = null
    ): PreparedCapture = withContext(Dispatchers.IO) {
        val targetFile = newSightingFile(context, capturedAtEpochMs)

        // Preserve the untouched full-resolution CameraX JPEG & full OEM EXIF (zero recompression)
        if (!sourceFile.renameTo(targetFile)) {
            sourceFile.copyTo(targetFile, overwrite = true)
        }
        stampMissingExifNonDestructively(targetFile, capturedAtEpochMs, geoTag)

        val orientation = readExifOrientation(targetFile)
        val decoded = decodeSampledBitmapFromFile(targetFile, MAX_SOURCE_EDGE_PX)
            ?: error("Unable to decode captured photo.")
        val upright = applyExifOrientation(decoded, orientation)
        try {
            val frame = buildInferenceFrame(upright, latencyProfile, localDetector)
            PreparedCapture(
                frame = frame,
                savedPhotoPath = targetFile.absolutePath
            )
        } finally {
            if (upright !== decoded) decoded.recycle()
            upright.recycle()
        }
    }

    suspend fun prepareFromUri(
        context: Context,
        uri: Uri,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null,
        capturedAtEpochMs: Long = System.currentTimeMillis()
    ): PreparedCapture = withContext(Dispatchers.IO) {
        val targetFile = newSightingFile(context, capturedAtEpochMs)
        val header = ByteArray(3)
        val headerRead = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.read(header)
        } ?: 0

        if (headerRead >= 3 && isJpegHeader(header)) {
            // Original gallery photo is already JPEG: copy bytes untouched (full res + full EXIF)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            } ?: error("Unable to open selected image.")

            val orientation = readExifOrientation(targetFile)
            val decoded = decodeSampledBitmapFromFile(targetFile, MAX_SOURCE_EDGE_PX)
                ?: error("Unable to decode selected image.")
            val upright = applyExifOrientation(decoded, orientation)
            try {
                val frame = buildInferenceFrame(upright, latencyProfile, localDetector)
                PreparedCapture(
                    frame = frame,
                    savedPhotoPath = targetFile.absolutePath
                )
            } finally {
                if (upright !== decoded) decoded.recycle()
                upright.recycle()
            }
        } else {
            // Non-JPEG import (PNG / HEIC / WebP): decode full resolution, save as Q95 JPEG,
            // and copy over any source EXIF tags (capture date, camera info, GPS).
            val sourceExifTags = mutableMapOf<String, String>()
            var orientation = ExifInterface.ORIENTATION_NORMAL
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    orientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                    for (tag in PRESERVED_EXIF_TAGS) {
                        exif.getAttribute(tag)?.let { value -> sourceExifTags[tag] = value }
                    }
                }
            }

            val fullDecoded = context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            } ?: error("Unable to decode selected image.")
            val upright = applyExifOrientation(fullDecoded, orientation)
            try {
                FileOutputStream(targetFile).use { out ->
                    upright.compress(Bitmap.CompressFormat.JPEG, STORAGE_JPEG_QUALITY, out)
                }
                runCatching {
                    ExifInterface(targetFile.absolutePath).apply {
                        for ((tag, value) in sourceExifTags) {
                            setAttribute(tag, value)
                        }
                        setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                        if (getAttribute(ExifInterface.TAG_SOFTWARE).isNullOrBlank()) {
                            setAttribute(ExifInterface.TAG_SOFTWARE, APP_SOFTWARE_TAG)
                        }
                        saveAttributes()
                    }
                }

                val working = scaleDownIfNeeded(upright, MAX_SOURCE_EDGE_PX)
                try {
                    val frame = buildInferenceFrame(working, latencyProfile, localDetector)
                    PreparedCapture(
                        frame = frame,
                        savedPhotoPath = targetFile.absolutePath
                    )
                } finally {
                    if (working !== upright) working.recycle()
                }
            } finally {
                if (upright !== fullDecoded) fullDecoded.recycle()
                upright.recycle()
            }
        }
    }

    suspend fun loadFrameFromSavedPath(
        savedPhotoPath: String,
        latencyProfile: LatencyProfile = LatencyProfile.ACCURATE,
        localDetector: LocalVehicleDetector? = null
    ): CapturedFrame =
        withContext(Dispatchers.IO) {
            val file = File(savedPhotoPath)
            val orientation = readExifOrientation(file)
            val decoded = decodeSampledBitmapFromFile(file, MAX_SOURCE_EDGE_PX)
                ?: error("Saved photo no longer exists.")
            val upright = applyExifOrientation(decoded, orientation)
            try {
                buildInferenceFrame(upright, latencyProfile, localDetector)
            } finally {
                if (upright !== decoded) decoded.recycle()
                upright.recycle()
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
     * Persists a full native-resolution upright live frame as a Q95 JPEG with complete EXIF
     * metadata (capture timestamp, timezone offset, device make/model, optics, and orientation).
     */
    suspend fun saveDisplayBitmap(
        context: Context,
        uprightBitmap: Bitmap,
        exifMetadata: ImageCaptureExifMetadata = ImageCaptureExifMetadata()
    ): String = withContext(Dispatchers.IO) {
        val targetFile = newSightingFile(context, exifMetadata.capturedAtEpochMs)

        FileOutputStream(targetFile).use { out ->
            uprightBitmap.compress(Bitmap.CompressFormat.JPEG, STORAGE_JPEG_QUALITY, out)
        }
        writeFullLiveExif(targetFile, exifMetadata)

        targetFile.absolutePath
    }

    private fun newSightingFile(context: Context, timestampMs: Long): File {
        val sightingsDir = File(context.filesDir, "sightings").apply { mkdirs() }
        return File(sightingsDir, "sighting_${timestampMs}_${System.nanoTime() % 100_000}.jpg")
    }

    private fun readExifOrientation(file: File): Int = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun stampMissingExifNonDestructively(
        file: File,
        capturedAtEpochMs: Long,
        geoTag: GeoTag? = null
    ) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            val dateStr = formatExifDateTime(capturedAtEpochMs)
            val subSec = formatExifSubSec(capturedAtEpochMs)
            val tzOffset = formatExifTimezoneOffset(capturedAtEpochMs)

            if (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank()) {
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateStr)
                exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, subSec)
                exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, tzOffset)
            }
            if (exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED).isNullOrBlank()) {
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dateStr)
                exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, subSec)
                exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, tzOffset)
            }
            if (exif.getAttribute(ExifInterface.TAG_DATETIME).isNullOrBlank()) {
                exif.setAttribute(ExifInterface.TAG_DATETIME, dateStr)
                exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME, subSec)
                exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, tzOffset)
            }
            if (exif.getAttribute(ExifInterface.TAG_MAKE).isNullOrBlank() && Build.MANUFACTURER.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            }
            if (exif.getAttribute(ExifInterface.TAG_MODEL).isNullOrBlank() && Build.MODEL.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            }
            if (geoTag != null && geoTag.isValid() && exif.latLong == null) {
                writeGeoTag(exif, geoTag)
            }
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, APP_SOFTWARE_TAG)
            exif.saveAttributes()
        }
    }

    private fun writeFullLiveExif(file: File, metadata: ImageCaptureExifMetadata) {
        runCatching {
            val exif = ExifInterface(file.absolutePath)
            val dateStr = formatExifDateTime(metadata.capturedAtEpochMs)
            val subSec = formatExifSubSec(metadata.capturedAtEpochMs)
            val tzOffset = formatExifTimezoneOffset(metadata.capturedAtEpochMs)

            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            exif.setAttribute(ExifInterface.TAG_DATETIME, dateStr)
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, dateStr)
            exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, dateStr)
            exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME, subSec)
            exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, subSec)
            exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, subSec)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, tzOffset)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, tzOffset)
            exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, tzOffset)
            if (Build.MANUFACTURER.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            }
            if (Build.MODEL.isNotBlank()) {
                exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            }
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, APP_SOFTWARE_TAG)

            metadata.focalLengthMm?.let { focal ->
                formatExifFocalLengthRational(focal)?.let {
                    exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, it)
                }
            }
            metadata.focalLength35mmEquiv?.takeIf { it > 0 }?.let { equiv ->
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, equiv.toString())
            }
            metadata.fNumber?.takeIf { it.isFinite() && it > 0f }?.let { aperture ->
                exif.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.2f", aperture))
            }
            metadata.exposureTimeNs?.let { ns ->
                formatExifExposureTimeSeconds(ns)?.let {
                    exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, it)
                }
            }
            metadata.isoSensitivity?.takeIf { it > 0 }?.let { iso ->
                exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, iso.toString())
            }
            metadata.digitalZoomRatio?.takeIf { it.isFinite() && it > 1.005f }?.let { zoom ->
                exif.setAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO, String.format(Locale.US, "%.2f", zoom))
            }
            metadata.geoTag?.takeIf { it.isValid() }?.let { geo ->
                writeGeoTag(exif, geo)
            }
            exif.saveAttributes()
        }
    }

    private fun writeGeoTag(exif: ExifInterface, geo: GeoTag) {
        exif.setLatLong(geo.latitude, geo.longitude)
        geo.altitudeMeters?.takeIf { it.isFinite() }?.let { altitude ->
            exif.setAltitude(altitude)
        }
    }

    internal fun isJpegHeader(bytes: ByteArray): Boolean =
        bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xD8 &&
            (bytes[2].toInt() and 0xFF) == 0xFF

    internal fun formatExifDateTime(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val sdf = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US)
        sdf.timeZone = timeZone
        return sdf.format(Date(epochMs))
    }

    internal fun formatExifSubSec(epochMs: Long): String {
        val ms = ((epochMs % 1000L) + 1000L) % 1000L
        return String.format(Locale.US, "%03d", ms)
    }

    internal fun formatExifTimezoneOffset(
        epochMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val offsetMs = timeZone.getOffset(epochMs)
        val sign = if (offsetMs >= 0) "+" else "-"
        val totalMinutes = abs(offsetMs) / 60_000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return String.format(Locale.US, "%s%02d:%02d", sign, hours, minutes)
    }

    internal fun formatExifFocalLengthRational(focalLengthMm: Float): String? {
        if (!focalLengthMm.isFinite() || focalLengthMm <= 0f) return null
        val hundredths = (focalLengthMm * 100f).roundToInt().coerceAtLeast(1)
        return "$hundredths/100"
    }

    internal fun formatExifExposureTimeSeconds(exposureTimeNs: Long): String? {
        if (exposureTimeNs <= 0L) return null
        val seconds = exposureTimeNs.toDouble() / 1_000_000_000.0
        return String.format(Locale.US, "%.6f", seconds)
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
