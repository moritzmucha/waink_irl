package com.waink.irl.ui.components

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.exifinterface.media.ExifInterface
import com.waink.irl.data.export.GalleryExporter
import com.waink.irl.data.export.SingleExportOutcome
import com.waink.irl.ui.theme.HudColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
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
    val gpsLocation: String?,
    val gpsLatitude: Double? = null,
    val gpsLongitude: Double? = null,
    val gpsAltitude: String? = null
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

    fun buildGeoMapUri(latitude: Double, longitude: Double, label: String? = null): String {
        val latStr = String.format(Locale.US, "%.6f", latitude)
        val lonStr = String.format(Locale.US, "%.6f", longitude)
        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanLabel != null) {
            val encoded = URLEncoder.encode(cleanLabel, "UTF-8").replace("+", "%20")
            "geo:$latStr,$lonStr?q=$latStr,$lonStr($encoded)"
        } else {
            "geo:$latStr,$lonStr?q=$latStr,$lonStr"
        }
    }

    fun buildOpenStreetMapUrl(latitude: Double, longitude: Double): String {
        val latStr = String.format(Locale.US, "%.6f", latitude)
        val lonStr = String.format(Locale.US, "%.6f", longitude)
        return "https://www.openstreetmap.org/?mlat=$latStr&mlon=$lonStr#map=16/$latStr/$lonStr"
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

suspend fun readPhotoGpsCoordinates(photoPath: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
    runCatching {
        val file = File(photoPath)
        if (!file.exists()) return@withContext null
        val coords = ExifInterface(file.absolutePath).latLong ?: return@withContext null
        if (coords.size >= 2 && coords[0].isFinite() && coords[1].isFinite()) {
            coords[0] to coords[1]
        } else {
            null
        }
    }.getOrNull()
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

    val gpsCoords = exif?.latLong
    val gps = gpsCoords?.let { coords ->
        PhotoFileInfoFormatter.formatGpsCoordinates(coords[0], coords[1])
    }
    val gpsAltitude = if (gpsCoords != null) {
        val rawAlt = exif.getAltitude(Double.NaN)
        if (rawAlt.isFinite()) "${rawAlt.roundToInt()} m" else null
    } else {
        null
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
        gpsLocation = gps,
        gpsLatitude = gpsCoords?.get(0),
        gpsLongitude = gpsCoords?.get(1),
        gpsAltitude = gpsAltitude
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
    onDismiss: () -> Unit,
    mapPinLabel: String? = null,
    capturedAtEpochMs: Long? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val info by produceState<PhotoFileInfo?>(initialValue = null, key1 = photoPath) {
        value = readPhotoFileInfo(photoPath)
    }

    var isExporting by remember(photoPath) { mutableStateOf(false) }
    var exportOutcome by remember(photoPath) { mutableStateOf<SingleExportOutcome?>(null) }
    var exportPermissionDenied by remember(photoPath) { mutableStateOf(false) }

    fun runExport() {
        if (isExporting) return
        exportPermissionDenied = false
        isExporting = true
        scope.launch {
            val timestamp = capturedAtEpochMs
                ?: File(photoPath).lastModified().takeIf { it > 0L }
                ?: System.currentTimeMillis()
            exportOutcome = GalleryExporter.exportPhoto(
                context = context,
                photoPath = photoPath,
                capturedAtEpochMs = timestamp,
                vehicleLabel = mapPinLabel
            )
            isExporting = false
        }
    }

    val legacyWritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            runExport()
        } else {
            exportPermissionDenied = true
        }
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
                    loaded.gpsAltitude?.let { add("Altitude" to it) }
                }
                val hasGpsRow = loaded.gpsLocation != null &&
                    loaded.gpsLatitude != null &&
                    loaded.gpsLongitude != null

                if (rows.isNotEmpty() || hasGpsRow) {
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
                                if (index < rows.lastIndex || hasGpsRow) {
                                    HorizontalDivider(color = HudColors.HairlineBorder.copy(alpha = 0.5f))
                                }
                            }

                            if (hasGpsRow) {
                                val lat = loaded.gpsLatitude!!
                                val lon = loaded.gpsLongitude!!
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 7.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "Location",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = HudColors.TextSecondary
                                        )
                                        Text(
                                            text = loaded.gpsLocation!!,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                fontFamily = FontFamily.Monospace
                                            ),
                                            color = HudColors.TextPrimary
                                        )
                                    }
                                    Surface(
                                        modifier = Modifier.clickable {
                                            openLocationInMaps(
                                                context = context,
                                                latitude = lat,
                                                longitude = lon,
                                                label = mapPinLabel
                                            )
                                        },
                                        shape = CutCornerShape(topStart = 7.dp, bottomEnd = 7.dp),
                                        color = HudColors.ElectricCyan.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, HudColors.ElectricCyan.copy(alpha = 0.7f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Map,
                                                contentDescription = "Show on map",
                                                tint = HudColors.ElectricCyan,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "SHOW ON MAP",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = HudColors.ElectricCyan,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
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

                // Export full-resolution JPEG + EXIF/GPS to Pictures/WAiNK_irl
                val alreadyDone = exportOutcome == SingleExportOutcome.EXPORTED ||
                    exportOutcome == SingleExportOutcome.ALREADY_EXISTS
                if (alreadyDone) {
                    OutlinedButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, HudColors.CashEmerald.copy(alpha = 0.65f)),
                        shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = HudColors.CashEmerald,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (exportOutcome == SingleExportOutcome.ALREADY_EXISTS) {
                                "ALREADY IN PICTURES/${GalleryExporter.ALBUM_FOLDER}"
                            } else {
                                "SAVED TO PICTURES/${GalleryExporter.ALBUM_FOLDER}"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = HudColors.CashEmerald
                        )
                    }
                } else {
                    Button(
                        onClick = {
                            if (GalleryExporter.hasExportPermission(context)) {
                                runExport()
                            } else {
                                legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                            }
                        },
                        enabled = !isExporting,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = HudColors.CashEmerald,
                            contentColor = HudColors.Obsidian
                        ),
                        shape = CutCornerShape(topStart = 10.dp, bottomEnd = 10.dp)
                    ) {
                        if (isExporting) {
                            CircularProgressIndicator(
                                color = HudColors.Obsidian,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("SAVING TO GALLERY...", style = MaterialTheme.typography.labelLarge)
                        } else {
                            Icon(
                                imageVector = Icons.Default.SaveAlt,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("SAVE TO GALLERY", style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }

                if (exportPermissionDenied) {
                    Text(
                        text = "Storage permission is required to save photos to the Gallery on this Android version.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HudColors.AlertCrimson
                    )
                } else if (exportOutcome == SingleExportOutcome.FAILED ||
                    exportOutcome == SingleExportOutcome.MISSING_SOURCE
                ) {
                    Text(
                        text = "Could not export photo to Gallery. Please try again.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HudColors.AlertCrimson
                    )
                }
            }
        }
    }
}

internal fun openLocationInMaps(
    context: Context,
    latitude: Double,
    longitude: Double,
    label: String?
) {
    val geoIntent = Intent(
        Intent.ACTION_VIEW,
        Uri.parse(PhotoFileInfoFormatter.buildGeoMapUri(latitude, longitude, label))
    )
    try {
        context.startActivity(geoIntent)
    } catch (_: ActivityNotFoundException) {
        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse(PhotoFileInfoFormatter.buildOpenStreetMapUrl(latitude, longitude))
        )
        runCatching { context.startActivity(webIntent) }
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
