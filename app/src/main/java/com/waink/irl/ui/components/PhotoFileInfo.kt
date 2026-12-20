package com.waink.irl.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.ui.theme.HudColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class PhotoFileInfo(
    val fileName: String,
    val fileExists: Boolean,
    val fileSizeBytes: Long,
    val widthPx: Int?,
    val heightPx: Int?,
    val formatLabel: String,
    val takenAt: String?,
    val device: String?,
    val software: String?,
    val orientation: String?,
    val focalLength: String?,
    val aperture: String?,
    val shutterSpeed: String?,
    val iso: String?,
    val digitalZoom: String?,
    val flash: String?,
    val whiteBalance: String?,
    val gpsLocation: String?
) {
    val hasCameraExif: Boolean
        get() = listOf(
            takenAt, device, software, focalLength, aperture,
            shutterSpeed, iso, digitalZoom, flash, whiteBalance, gpsLocation
        ).any { it != null }
}

internal object PhotoFileInfoFormatter {

    fun formatByteSize(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1_024L -> "$safe B"
            safe < 1_024L * 1_024L -> {
                val kb = safe / 1_024.0
                if (kb >= 100.0) String.format(Locale.US, "%.0f KB", kb)
                else String.format(Locale.US, "%.1f KB", kb)
            }
            safe < 1_024L * 1_024L * 1_024L -> {
                val mb = safe / (1_024.0 * 1_024.0)
                if (mb >= 100.0) String.format(Locale.US, "%.1f MB", mb)
                else String.format(Locale.US, "%.2f MB", mb)
            }
            else -> {
                val gb = safe / (1_024.0 * 1_024.0 * 1_024.0)
                String.format(Locale.US, "%.2f GB", gb)
            }
        }
    }

    fun formatMegapixels(widthPx: Int?, heightPx: Int?): String? {
        if (widthPx == null || heightPx == null || widthPx <= 0 || heightPx <= 0) return null
        val mp = (widthPx.toDouble() * heightPx.toDouble()) / 1_000_000.0
        return if (mp >= 1.0) {
            String.format(Locale.US, "%.1f MP", mp)
        } else {
            String.format(Locale.US, "%.2f MP", mp)
        }
    }

    fun parseExifRationalOrDecimal(raw: String?): Double? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val slash = trimmed.indexOf('/')
        if (slash > 0) {
            val num = trimmed.substring(0, slash).trim().toDoubleOrNull() ?: return null
            val den = trimmed.substring(slash + 1).trim().toDoubleOrNull() ?: return null
            if (den == 0.0 || !num.isFinite() || !den.isFinite()) return null
            return num / den
        }
        return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun formatShutterSpeed(exposureSeconds: Double?): String? {
        if (exposureSeconds == null || !exposureSeconds.isFinite() || exposureSeconds <= 0.0) return null
        return if (exposureSeconds < 0.5) {
            val denom = (1.0 / exposureSeconds).roundToInt().coerceAtLeast(1)
            "1/$denom s"
        } else if (abs(exposureSeconds - exposureSeconds.roundToInt()) < 0.05) {
            "${exposureSeconds.roundToInt()} s"
        } else {
            String.format(Locale.US, "%.1f s", exposureSeconds)
        }
    }

    fun formatAperture(fNumber: Double?): String? {
        if (fNumber == null || !fNumber.isFinite() || fNumber <= 0.0) return null
        val rounded = (fNumber * 10.0).roundToInt() / 10.0
        return if (abs(rounded - rounded.roundToInt()) < 0.05) {
            "f/${rounded.roundToInt()}"
        } else {
            String.format(Locale.US, "f/%.1f", rounded)
        }
    }

    fun formatFocalLength(focalMm: Double?, equiv35mm: Int?): String? {
        val phys = focalMm?.takeIf { it.isFinite() && it > 0.0 }?.let {
            String.format(Locale.US, "%.2f mm", it).replace(".00 mm", " mm")
        }
        val equiv = equiv35mm?.takeIf { it > 0 }?.let { "$it mm eq." }
        return when {
            phys != null && equiv != null -> "$phys ($equiv)"
            phys != null -> phys
            equiv != null -> equiv
            else -> null
        }
    }

    fun formatCameraLabel(make: String?, model: String?): String? {
        val cleanMake = make?.trim()?.takeIf { it.isNotEmpty() }
        val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cleanMake != null && cleanModel != null -> {
                if (cleanModel.startsWith(cleanMake, ignoreCase = true)) cleanModel
                else "$cleanMake $cleanModel"
            }
            cleanModel != null -> cleanModel
            cleanMake != null -> cleanMake
            else -> null
        }
    }

    fun formatExifDateDisplay(rawDate: String?, offsetTime: String?): String? {
        val clean = rawDate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // EXIF dates use "yyyy:MM:dd HH:mm:ss" -> convert date colons to dashes for readability
        val normalized = if (clean.length >= 10 && clean[4] == ':' && clean[7] == ':') {
            clean.substring(0, 4) + "-" + clean.substring(5, 7) + "-" + clean.substring(8)
        } else {
            clean
        }
        val tz = offsetTime?.trim()?.takeIf { it.isNotEmpty() }
        return if (tz != null) "$normalized ($tz)" else normalized
    }

    fun formatGpsCoordinates(latitude: Double, longitude: Double): String {
        val latDir = if (latitude >= 0.0) "N" else "S"
        val lonDir = if (longitude >= 0.0) "E" else "W"
        return String.format(
            Locale.US,
            "%.4f° %s, %.4f° %s",
            abs(latitude),
            latDir,
            abs(longitude),
            lonDir
        )
    }

    fun orientationLabel(exifOrientation: Int): String = when (exifOrientation) {
        ExifInterface.ORIENTATION_NORMAL -> "Normal (0°)"
        ExifInterface.ORIENTATION_ROTATE_90 -> "Rotated 90° CW"
        ExifInterface.ORIENTATION_ROTATE_180 -> "Rotated 180°"
        ExifInterface.ORIENTATION_ROTATE_270 -> "Rotated 270° CW"
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> "Flipped horizontal"
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> "Flipped vertical"
        ExifInterface.ORIENTATION_TRANSPOSE -> "Transposed"
        ExifInterface.ORIENTATION_TRANSVERSE -> "Transverse"
        else -> "Unspecified"
    }
}

suspend fun readPhotoFileInfo(photoPath: String): PhotoFileInfo = withContext(Dispatchers.IO) {
    val file = File(photoPath)
    val exists = file.exists()
    val sizeBytes = if (exists) file.length() else 0L

    var width: Int? = null
    var height: Int? = null
    var mimeType: String? = null
    if (exists) {
        runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            if (opts.outWidth > 0 && opts.outHeight > 0) {
                width = opts.outWidth
                height = opts.outHeight
            }
            mimeType = opts.outMimeType
        }
    }

    val exif = if (exists) runCatching { ExifInterface(file.absolutePath) }.getOrNull() else null
    val rawOrientation = exif?.getAttributeInt(
        ExifInterface.TAG_ORIENTATION,
        ExifInterface.ORIENTATION_UNDEFINED
    ) ?: ExifInterface.ORIENTATION_UNDEFINED

    val swapped = rawOrientation == ExifInterface.ORIENTATION_ROTATE_90 ||
        rawOrientation == ExifInterface.ORIENTATION_ROTATE_270 ||
        rawOrientation == ExifInterface.ORIENTATION_TRANSPOSE ||
        rawOrientation == ExifInterface.ORIENTATION_TRANSVERSE
    val displayW = if (swapped) height else width
    val displayH = if (swapped) width else height

    val formatLabel = when {
        mimeType?.contains("jpeg", ignoreCase = true) == true -> "JPEG"
        mimeType?.contains("webp", ignoreCase = true) == true -> "WebP"
        mimeType?.contains("png", ignoreCase = true) == true -> "PNG"
        mimeType?.contains("heic", ignoreCase = true) == true ||
            mimeType?.contains("heif", ignoreCase = true) == true -> "HEIF"
        else -> file.extension.uppercase(Locale.US).ifBlank { "IMAGE" }
    }

    val takenRaw = exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
        ?: exif?.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
        ?: exif?.getAttribute(ExifInterface.TAG_DATETIME)
    val offsetRaw = exif?.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        ?: exif?.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED)
        ?: exif?.getAttribute(ExifInterface.TAG_OFFSET_TIME)

    val focalMm = PhotoFileInfoFormatter.parseExifRationalOrDecimal(
        exif?.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
    )
    val equiv35 = exif?.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        ?.takeIf { it > 0 }
    val fNumber = PhotoFileInfoFormatter.parseExifRationalOrDecimal(
        exif?.getAttribute(ExifInterface.TAG_F_NUMBER)
    )
    val exposureSec = PhotoFileInfoFormatter.parseExifRationalOrDecimal(
        exif?.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)
    )
    val isoVal = exif?.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
        ?.trim()
        ?.toIntOrNull()
        ?.takeIf { it > 0 }
    val digitalZoomVal = PhotoFileInfoFormatter.parseExifRationalOrDecimal(
        exif?.getAttribute(ExifInterface.TAG_DIGITAL_ZOOM_RATIO)
    )?.takeIf { it > 1.01 }

    val flashVal = exif?.getAttributeInt(ExifInterface.TAG_FLASH, -1)
        ?.takeIf { it >= 0 }
        ?.let { bits -> if ((bits and 1) != 0) "Fired" else "Did not fire" }

    val wbVal = exif?.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, -1)
        ?.let { wb ->
            when (wb) {
                ExifInterface.WHITE_BALANCE_AUTO.toInt() -> "Auto"
                ExifInterface.WHITE_BALANCE_MANUAL.toInt() -> "Manual"
                else -> null
            }
        }

    val gps = exif?.latLong?.let { coords ->
        PhotoFileInfoFormatter.formatGpsCoordinates(coords[0], coords[1])
    }

    PhotoFileInfo(
        fileName = file.name,
        fileExists = exists,
        fileSizeBytes = sizeBytes,
        widthPx = displayW,
        heightPx = displayH,
        formatLabel = formatLabel,
        takenAt = PhotoFileInfoFormatter.formatExifDateDisplay(takenRaw, offsetRaw),
        device = PhotoFileInfoFormatter.formatCameraLabel(
            exif?.getAttribute(ExifInterface.TAG_MAKE),
            exif?.getAttribute(ExifInterface.TAG_MODEL)
        ),
        software = exif?.getAttribute(ExifInterface.TAG_SOFTWARE)?.trim()?.takeIf { it.isNotEmpty() },
        orientation = if (rawOrientation != ExifInterface.ORIENTATION_UNDEFINED) {
            PhotoFileInfoFormatter.orientationLabel(rawOrientation)
        } else {
            null
        },
        focalLength = PhotoFileInfoFormatter.formatFocalLength(focalMm, equiv35),
        aperture = PhotoFileInfoFormatter.formatAperture(fNumber),
        shutterSpeed = PhotoFileInfoFormatter.formatShutterSpeed(exposureSec),
        iso = isoVal?.let { "ISO $it" },
        digitalZoom = digitalZoomVal?.let { String.format(Locale.US, "%.1f×", it) },
        flash = flashVal,
        whiteBalance = wbVal,
        gpsLocation = gps
    )
}

/**
 * Tactical HUD modal bottom sheet showing image file size, dimensions, and embedded EXIF metadata,
 * kept completely separate from vehicle recognition/appraisal telemetry.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PhotoFileInfoBottomSheet(
    photoPath: String,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val info by produceState<PhotoFileInfo?>(initialValue = null, key1 = photoPath) {
        value = readPhotoFileInfo(photoPath)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = HudColors.SurfaceDark,
        contentColor = HudColors.TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "FILE & EXIF INFO",
                    style = MaterialTheme.typography.headlineSmall,
                    color = HudColors.TextPrimary
                )
                Text(
                    text = info?.fileName ?: File(photoPath).name,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = HudColors.ElectricCyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            val loaded = info
            if (loaded == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = HudColors.CashEmerald)
                }
            } else if (!loaded.fileExists) {
                Text(
                    text = "Saved image file is no longer available on disk.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = HudColors.AlertCrimson
                )
            } else {
                // Quick file telemetry strip
                Surface(
                    shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
                    color = HudColors.SurfaceElevated,
                    border = BorderStroke(1.dp, HudColors.HairlineBorder)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FileTelemetryCell(
                            label = "FILE SIZE",
                            value = PhotoFileInfoFormatter.formatByteSize(loaded.fileSizeBytes),
                            valueColor = HudColors.CashEmerald
                        )
                        val resolution = if (loaded.widthPx != null && loaded.heightPx != null) {
                            "${loaded.widthPx} × ${loaded.heightPx}"
                        } else {
                            "—"
                        }
                        FileTelemetryCell(
                            label = "RESOLUTION",
                            value = resolution,
                            valueColor = HudColors.TextPrimary
                        )
                        val mpOrFormat = PhotoFileInfoFormatter.formatMegapixels(loaded.widthPx, loaded.heightPx)
                            ?: loaded.formatLabel
                        FileTelemetryCell(
                            label = loaded.formatLabel,
                            value = mpOrFormat,
                            valueColor = HudColors.ElectricCyan
                        )
                    }
                }

                // Optical camera pills (focal length, aperture, shutter, ISO, digital zoom)
                val opticsPills = listOfNotNull(
                    loaded.focalLength,
                    loaded.aperture,
                    loaded.shutterSpeed,
                    loaded.iso,
                    loaded.digitalZoom?.let { "Zoom $it" }
                )
                if (opticsPills.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "CAMERA OPTICS",
                            style = MaterialTheme.typography.labelSmall,
                            color = HudColors.TextMuted
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            opticsPills.forEach { chip ->
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = HudColors.SurfaceElevated,
                                    border = BorderStroke(1.dp, HudColors.HairlineBorder)
                                ) {
                                    Text(
                                        text = chip,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold
                                        ),
                                        color = HudColors.TextPrimary,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Detailed EXIF key/value rows
                val rows = buildList {
                    loaded.takenAt?.let { add("Taken" to it) }
                    loaded.device?.let { add("Device" to it) }
                    loaded.software?.let { add("Software" to it) }
                    loaded.orientation?.let { add("Orientation" to it) }
                    loaded.flash?.let { add("Flash" to it) }
                    loaded.whiteBalance?.let { add("White balance" to it) }
                    loaded.gpsLocation?.let { add("Location" to it) }
                }

                if (rows.isNotEmpty()) {
                    Surface(
                        shape = CutCornerShape(topStart = 12.dp, bottomEnd = 12.dp),
                        color = HudColors.SurfaceElevated,
                        border = BorderStroke(1.dp, HudColors.HairlineBorder)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            rows.forEachIndexed { index, (label, value) ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = HudColors.TextSecondary,
                                        modifier = Modifier.padding(end = 12.dp)
                                    )
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace
                                        ),
                                        color = HudColors.TextPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (index < rows.lastIndex) {
                                    HorizontalDivider(color = HudColors.HairlineBorder.copy(alpha = 0.5f))
                                }
                            }
                        }
                    }
                } else if (!loaded.hasCameraExif) {
                    Text(
                        text = "No camera EXIF metadata embedded in this image.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HudColors.TextMuted
                    )
                }
            }
        }
    }
}

@Composable
private fun FileTelemetryCell(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = HudColors.TextMuted
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold
            ),
            color = valueColor
        )
    }
}
