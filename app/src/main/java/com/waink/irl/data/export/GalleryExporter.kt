package com.waink.irl.data.export

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.waink.irl.domain.model.VehicleSighting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class SingleExportOutcome {
    EXPORTED,
    ALREADY_EXISTS,
    MISSING_SOURCE,
    FAILED
}

data class BulkExportSummary(
    val exportedCount: Int,
    val skippedAlreadyExportedCount: Int,
    val failedCount: Int
) {
    fun formatStatusMessage(): String = when {
        exportedCount == 0 && skippedAlreadyExportedCount > 0 && failedCount == 0 ->
            "All $skippedAlreadyExportedCount ${plural(skippedAlreadyExportedCount)} already in Pictures/WAiNK_irl."
        exportedCount > 0 && skippedAlreadyExportedCount == 0 && failedCount == 0 ->
            "Exported $exportedCount ${plural(exportedCount)} to Pictures/WAiNK_irl."
        exportedCount > 0 && skippedAlreadyExportedCount > 0 && failedCount == 0 ->
            "Exported $exportedCount new ${plural(exportedCount)} ($skippedAlreadyExportedCount already saved)."
        exportedCount > 0 && failedCount > 0 ->
            "Exported $exportedCount ${plural(exportedCount)}, $failedCount failed."
        failedCount > 0 ->
            "Failed to export $failedCount ${plural(failedCount)}."
        else ->
            "No photos to export."
    }

    private fun plural(count: Int): String = if (count == 1) "photo" else "photos"
}

/**
 * Exports untouched full-resolution sighting JPEGs (with all EXIF & GPS tags intact) to the
 * public `Pictures/WAiNK_irl` album via [MediaStore] so Google Photos and gallery apps index
 * them natively with zero recompression.
 */
object GalleryExporter {

    const val ALBUM_FOLDER = "WAiNK_irl"
    private val RELATIVE_PICTURES_PATH = "${Environment.DIRECTORY_PICTURES}/$ALBUM_FOLDER"

    fun needsLegacyWritePermission(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    fun hasExportPermission(context: Context): Boolean {
        if (!needsLegacyWritePermission()) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun exportPhoto(
        context: Context,
        photoPath: String,
        capturedAtEpochMs: Long,
        vehicleLabel: String? = null
    ): SingleExportOutcome = withContext(Dispatchers.IO) {
        val sourceFile = File(photoPath)
        if (!sourceFile.exists() || !sourceFile.isFile) {
            return@withContext SingleExportOutcome.MISSING_SOURCE
        }
        val displayName = buildExportFilename(
            capturedAtEpochMs = capturedAtEpochMs,
            vehicleLabel = vehicleLabel
        )
        exportFileInternal(
            context = context,
            sourceFile = sourceFile,
            displayName = displayName,
            capturedAtEpochMs = capturedAtEpochMs
        )
    }

    suspend fun exportSightings(
        context: Context,
        sightings: List<VehicleSighting>,
        onProgress: (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): BulkExportSummary = withContext(Dispatchers.IO) {
        var exported = 0
        var skipped = 0
        var failed = 0
        val total = sightings.size

        sightings.forEachIndexed { index, sighting ->
            val label = "${sighting.recognition.make} ${sighting.recognition.fullModelTitle}".trim()
            val outcome = exportPhoto(
                context = context,
                photoPath = sighting.photoPath,
                capturedAtEpochMs = sighting.capturedAtEpochMs,
                vehicleLabel = label
            )
            when (outcome) {
                SingleExportOutcome.EXPORTED -> exported++
                SingleExportOutcome.ALREADY_EXISTS -> skipped++
                SingleExportOutcome.MISSING_SOURCE,
                SingleExportOutcome.FAILED -> failed++
            }
            onProgress(index + 1, total)
        }

        BulkExportSummary(
            exportedCount = exported,
            skippedAlreadyExportedCount = skipped,
            failedCount = failed
        )
    }

    private fun exportFileInternal(
        context: Context,
        sourceFile: File,
        displayName: String,
        capturedAtEpochMs: Long
    ): SingleExportOutcome {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            exportViaMediaStoreQ(context, sourceFile, displayName, capturedAtEpochMs)
        } else {
            exportViaLegacyPicturesDir(context, sourceFile, displayName)
        }
    }

    private fun exportViaMediaStoreQ(
        context: Context,
        sourceFile: File,
        displayName: String,
        capturedAtEpochMs: Long
    ): SingleExportOutcome {
        val resolver = context.contentResolver
        val relativeWithSlash = "$RELATIVE_PICTURES_PATH/"

        if (mediaStoreEntryExists(context, displayName, relativeWithSlash)) {
            return SingleExportOutcome.ALREADY_EXISTS
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, relativeWithSlash)
            put(MediaStore.Images.Media.DATE_TAKEN, capturedAtEpochMs)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val uri = runCatching {
            resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return SingleExportOutcome.FAILED

        return try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(sourceFile).use { input ->
                    input.copyTo(out)
                }
            } ?: run {
                resolver.delete(uri, null, null)
                return SingleExportOutcome.FAILED
            }

            val finishValues = ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }
            resolver.update(uri, finishValues, null, null)
            SingleExportOutcome.EXPORTED
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            SingleExportOutcome.FAILED
        }
    }

    private fun mediaStoreEntryExists(
        context: Context,
        displayName: String,
        relativePathWithSlash: String
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val projection = arrayOf(MediaStore.Images.Media._ID)
        val selection =
            "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND " +
                "(${MediaStore.Images.Media.RELATIVE_PATH} = ? OR ${MediaStore.Images.Media.RELATIVE_PATH} = ?)"
        val selectionArgs = arrayOf(
            displayName,
            relativePathWithSlash,
            relativePathWithSlash.trimEnd('/')
        )
        return runCatching {
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor -> cursor.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    private fun exportViaLegacyPicturesDir(
        context: Context,
        sourceFile: File,
        displayName: String
    ): SingleExportOutcome {
        return try {
            val picturesRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            val albumDir = File(picturesRoot, ALBUM_FOLDER).apply { mkdirs() }
            val dest = File(albumDir, displayName)
            if (dest.exists() && dest.length() > 0L) {
                return SingleExportOutcome.ALREADY_EXISTS
            }
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(dest).use { out ->
                    input.copyTo(out)
                }
            }
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf("image/jpeg"), null)
            SingleExportOutcome.EXPORTED
        } catch (_: Exception) {
            SingleExportOutcome.FAILED
        }
    }

    /**
     * Builds a deterministic, filesystem-safe filename for gallery exports so repeat exports
     * recognize and skip already-exported sightings cleanly.
     */
    internal fun buildExportFilename(
        capturedAtEpochMs: Long,
        vehicleLabel: String? = null,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val sdf = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply {
            this.timeZone = timeZone
        }
        val stamp = sdf.format(Date(capturedAtEpochMs))
        val sanitizedLabel = sanitizeFilenameSegment(vehicleLabel)
        return if (sanitizedLabel.isNotEmpty()) {
            "WAiNK_irl_${stamp}_${sanitizedLabel}.jpg"
        } else {
            "WAiNK_irl_${stamp}.jpg"
        }
    }

    internal fun sanitizeFilenameSegment(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val collapsed = raw.trim()
            .replace(Regex("[^A-Za-z0-9]+"), "_")
            .trim('_')
        return collapsed.take(48).trimEnd('_')
    }
}
