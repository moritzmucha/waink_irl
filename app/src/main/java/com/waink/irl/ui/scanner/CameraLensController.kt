package com.waink.irl.ui.scanner

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Represents a selectable camera lens or optical zoom stop exposed by the device.
 */
data class CameraLensOption(
    val id: String,
    val cameraId: String?,
    val label: String,
    val roleLabel: String,
    val virtualZoomFactor: Float,
    val targetNativeZoomRatio: Float,
    val isLogicalZoomStop: Boolean,
    val cameraMinNativeZoom: Float = 1.0f,
    val cameraMaxNativeZoom: Float = 8.0f,
    val physicalFocalLengthMm: Float? = null,
    val focalLength35mmEquiv: Int? = null
)

data class CameraZoomSystem(
    val lenses: List<CameraLensOption>,
    val minVirtualZoom: Float,
    val maxVirtualZoom: Float,
    val primaryCameraId: String?
) {
    // These lists only change during discovery. Avoid sorting and grouping on every touch.
    internal val sortedLenses = lenses.sortedBy { it.virtualZoomFactor }
    val defaultLens = sortedLenses.minBy { abs(it.virtualZoomFactor - 1.0f) }
    internal val physicalCameras = if (lenses.all { it.isLogicalZoomStop }) {
        emptyList()
    } else {
        sortedLenses.groupBy { it.cameraId }.values.map { group ->
            group.firstOrNull { abs(it.virtualZoomFactor - 1.0f) < 0.05f } ?: group.first()
        }.sortedBy { it.virtualZoomFactor }
    }

    fun nextLensAfter(current: CameraLensOption): CameraLensOption {
        if (lenses.size <= 1) return current
        val idx = lenses.indexOfFirst { it.id == current.id }
        val nextIdx = if (idx == -1) 0 else (idx + 1) % lenses.size
        return lenses[nextIdx]
    }

    companion object {
        val FALLBACK_SINGLE_LENS = CameraZoomSystem(
            lenses = listOf(
                CameraLensOption(
                    id = "default:1.0",
                    cameraId = null,
                    label = "1×",
                    roleLabel = "WIDE",
                    virtualZoomFactor = 1.0f,
                    targetNativeZoomRatio = 1.0f,
                    isLogicalZoomStop = true
                )
            ),
            minVirtualZoom = 1.0f,
            maxVirtualZoom = 4.0f,
            primaryCameraId = null
        )
    }
}

data class ResolvedZoomTarget(
    val activeLens: CameraLensOption,
    val cameraIdToBind: String?,
    val nativeZoomRatio: Float,
    val displayVirtualZoom: Float
)

/**
 * Raw hardware description of a back-facing camera discovered via CameraX/Camera2.
 * Kept pure Kotlin so lens classification & auto-switching can be thoroughly unit-tested.
 */
internal data class DiscoveredBackCamera(
    val cameraId: String,
    val isPrimaryBack: Boolean,
    val minZoomRatio: Float,
    val maxZoomRatio: Float,
    val equiv35mmFocalLength: Float?,
    val physicalSubCameraEquiv35mm: List<Float> = emptyList(),
    val physicalFocalLengthMm: Float? = null
)

object CameraLensResolver {

    private const val HYSTERESIS_MARGIN = 0.06f
    private const val FULL_FRAME_DIAGONAL_MM = 43.2666f

    internal fun compute35mmEquivalent(
        focalLengthMm: Float?,
        sensorWidthMm: Float?,
        sensorHeightMm: Float?
    ): Float? {
        if (focalLengthMm == null || focalLengthMm <= 0f) return null
        if (sensorWidthMm == null || sensorHeightMm == null || sensorWidthMm <= 0f || sensorHeightMm <= 0f) {
            return null
        }
        val diagonal = hypot(sensorWidthMm.toDouble(), sensorHeightMm.toDouble()).toFloat()
        if (diagonal <= 0f) return null
        return focalLengthMm * (FULL_FRAME_DIAGONAL_MM / diagonal)
    }

    internal fun buildZoomSystem(cameras: List<DiscoveredBackCamera>): CameraZoomSystem {
        if (cameras.isEmpty()) return CameraZoomSystem.FALLBACK_SINGLE_LENS

        val primary = cameras.firstOrNull { it.isPrimaryBack } ?: cameras.first()
        val primaryMin = primary.minZoomRatio.coerceAtLeast(0.3f)
        val primaryMax = primary.maxZoomRatio.coerceAtLeast(1.0f)

        // Determine main 1x reference focal length (around ~24-28mm equiv on most phones)
        val mainEquiv = resolveMainFocalLength(primary)
        val options = mutableListOf<CameraLensOption>()

        // 1. If the logical primary camera itself supports ultra-wide (< 0.95x), add its UW stop
        if (primaryMin < 0.95f) {
            val uwFactor = roundZoomStop(primaryMin)
            options += CameraLensOption(
                id = "logical:${primary.cameraId}:$uwFactor",
                cameraId = primary.cameraId,
                label = formatZoomLabel(uwFactor),
                roleLabel = "UW",
                virtualZoomFactor = uwFactor,
                targetNativeZoomRatio = primaryMin,
                isLogicalZoomStop = true,
                cameraMinNativeZoom = primaryMin,
                cameraMaxNativeZoom = primaryMax,
                focalLength35mmEquiv = mainEquiv?.let { (it * uwFactor).roundToInt() }
            )
        }

        // 2. Always include the 1x primary wide lens
        options += CameraLensOption(
            id = "logical:${primary.cameraId}:1.0",
            cameraId = primary.cameraId,
            label = "1×",
            roleLabel = "WIDE",
            virtualZoomFactor = 1.0f,
            targetNativeZoomRatio = 1.0f,
            isLogicalZoomStop = true,
            cameraMinNativeZoom = primaryMin,
            cameraMaxNativeZoom = primaryMax,
            physicalFocalLengthMm = primary.physicalFocalLengthMm,
            focalLength35mmEquiv = mainEquiv?.roundToInt()
        )

        // 3. Add physical telephoto stops exposed inside the logical multi-camera (API 28+)
        val logicalTeleFactors = mutableListOf<Float>()
        if (mainEquiv != null && primary.physicalSubCameraEquiv35mm.isNotEmpty()) {
            primary.physicalSubCameraEquiv35mm.forEach { subEquiv ->
                val ratio = subEquiv / mainEquiv
                if (ratio >= 1.65f && ratio <= primaryMax + 0.25f) {
                    val cleanStop = roundTeleStop(ratio).coerceAtMost(primaryMax)
                    if (logicalTeleFactors.none { abs(it - cleanStop) < 0.35f }) {
                        logicalTeleFactors += cleanStop
                    }
                }
            }
        }
        logicalTeleFactors.sort()

        if (logicalTeleFactors.isNotEmpty()) {
            // If there's a 3x/5x tele, also add a handy 2x stop when the device supports it
            if (logicalTeleFactors.first() >= 2.8f && primaryMax >= 2.0f) {
                options += logicalTeleOption(primary, 2.0f, primaryMin, primaryMax)
            }
            logicalTeleFactors.forEach { stop ->
                options += logicalTeleOption(primary, stop, primaryMin, primaryMax)
            }
        } else if (primaryMax >= 2.0f) {
            // OEMs frequently hide physicalCameraIds behind the logical HAL; offer clean zoom stops
            options += logicalTeleOption(primary, 2.0f, primaryMin, primaryMax)
            if (primaryMax >= 5.0f) {
                val secondTele = if (primaryMax >= 10.0f) 5.0f else 3.0f
                options += logicalTeleOption(primary, secondTele, primaryMin, primaryMax)
            }
        }

        // 4. Add any DISCRETE back physical cameras whose focal range isn't already covered by primary
        if (mainEquiv != null) {
            cameras.filter { it.cameraId != primary.cameraId }.forEach { other ->
                val otherEquiv = other.equiv35mmFocalLength ?: return@forEach
                val rawFactor = otherEquiv / mainEquiv
                when {
                    // Separate ultra-wide camera when primary logical camera starts at 1.0x
                    rawFactor < 0.82f && primaryMin >= 0.95f -> {
                        val uwFactor = roundZoomStop(rawFactor).coerceIn(0.4f, 0.8f)
                        if (options.none { abs(it.virtualZoomFactor - uwFactor) < 0.15f }) {
                            options += CameraLensOption(
                                id = "discrete:${other.cameraId}:$uwFactor",
                                cameraId = other.cameraId,
                                label = formatZoomLabel(uwFactor),
                                roleLabel = "UW",
                                virtualZoomFactor = uwFactor,
                                targetNativeZoomRatio = 1.0f,
                                isLogicalZoomStop = false,
                                cameraMinNativeZoom = other.minZoomRatio.coerceAtLeast(1.0f),
                                cameraMaxNativeZoom = other.maxZoomRatio.coerceAtLeast(1.0f),
                                physicalFocalLengthMm = other.physicalFocalLengthMm,
                                focalLength35mmEquiv = otherEquiv.roundToInt()
                            )
                        }
                    }

                    // Separate telephoto camera not already represented
                    rawFactor >= 1.75f -> {
                        val teleFactor = roundTeleStop(rawFactor)
                        val alreadyCoveredByDiscrete = options.any {
                            !it.isLogicalZoomStop && abs(it.virtualZoomFactor - teleFactor) < 0.35f
                        }
                        if (!alreadyCoveredByDiscrete) {
                            // Replace an inferred digital-only stop at the same factor with the true physical tele
                            options.removeAll {
                                it.isLogicalZoomStop &&
                                    it.virtualZoomFactor > 1.5f &&
                                    abs(it.virtualZoomFactor - teleFactor) < 0.45f
                            }
                            options += CameraLensOption(
                                id = "discrete:${other.cameraId}:$teleFactor",
                                cameraId = other.cameraId,
                                label = formatZoomLabel(teleFactor),
                                roleLabel = "TELE",
                                virtualZoomFactor = teleFactor,
                                targetNativeZoomRatio = 1.0f,
                                isLogicalZoomStop = false,
                                cameraMinNativeZoom = other.minZoomRatio.coerceAtLeast(1.0f),
                                cameraMaxNativeZoom = other.maxZoomRatio.coerceAtLeast(1.0f),
                                physicalFocalLengthMm = other.physicalFocalLengthMm,
                                focalLength35mmEquiv = otherEquiv.roundToInt()
                            )
                        }
                    }
                }
            }
        }

        val sorted = options
            .sortedBy { it.virtualZoomFactor }
            .distinctBy { it.label }

        val minVirtual = sorted.minOf { it.virtualZoomFactor }.coerceAtMost(primaryMin)
        val maxVirtualFromDiscrete = sorted
            .filter { !it.isLogicalZoomStop }
            .maxOfOrNull { it.virtualZoomFactor * it.cameraMaxNativeZoom }
            ?: primaryMax
        val maxVirtual = maxOf(primaryMax, maxVirtualFromDiscrete).coerceAtMost(20.0f)

        return CameraZoomSystem(
            lenses = sorted,
            minVirtualZoom = minVirtual,
            maxVirtualZoom = maxVirtual,
            primaryCameraId = primary.cameraId
        )
    }

    /**
     * Resolves a desired virtual zoom ratio (e.g. from pinch-to-zoom) into:
     * - Which physical camera ID should be bound (auto-switching discrete lenses if present)
     * - What native `cameraControl.setZoomRatio(...)` value to apply
     * - Which lens chip should be highlighted in the HUD
     */
    fun resolveZoom(
        system: CameraZoomSystem,
        currentLens: CameraLensOption,
        desiredVirtualZoom: Float
    ): ResolvedZoomTarget {
        val clamped = desiredVirtualZoom.coerceIn(system.minVirtualZoom, system.maxVirtualZoom)
        val highlighted = system.sortedLenses.lastOrNull { clamped >= it.virtualZoomFactor - 0.05f }
            ?: system.sortedLenses.first()

        if (system.physicalCameras.isEmpty()) {
            // Pure logical multi-camera: Android's Camera2 HAL switches physical sensors seamlessly
            // when setZoomRatio crosses lens thresholds.
            val nativeZoom = clamped.coerceIn(
                highlighted.cameraMinNativeZoom,
                highlighted.cameraMaxNativeZoom
            )
            return ResolvedZoomTarget(
                activeLens = highlighted,
                cameraIdToBind = system.primaryCameraId,
                nativeZoomRatio = nativeZoom,
                displayVirtualZoom = clamped
            )
        }

        val chosenPhysical = selectPhysicalCameraWithHysteresis(
            physicalCameras = system.physicalCameras,
            currentCameraId = currentLens.cameraId,
            virtualZoom = clamped
        )

        val baseFactor = chosenPhysical.virtualZoomFactor.coerceAtLeast(0.1f)
        val nativeZoom = if (chosenPhysical.isLogicalZoomStop) {
            clamped.coerceIn(chosenPhysical.cameraMinNativeZoom, chosenPhysical.cameraMaxNativeZoom)
        } else {
            (clamped / baseFactor).coerceIn(
                chosenPhysical.cameraMinNativeZoom,
                chosenPhysical.cameraMaxNativeZoom
            )
        }

        val activeLens = if (highlighted.cameraId == chosenPhysical.cameraId) {
            highlighted
        } else {
            chosenPhysical
        }

        return ResolvedZoomTarget(
            activeLens = activeLens,
            cameraIdToBind = chosenPhysical.cameraId,
            nativeZoomRatio = nativeZoom,
            displayVirtualZoom = clamped
        )
    }

    fun formatZoomLabel(zoom: Float): String {
        val roundedTenth = (zoom * 10f).roundToInt() / 10f
        return if (abs(roundedTenth - roundedTenth.roundToInt()) < 0.05f) {
            "${roundedTenth.roundToInt()}×"
        } else {
            String.format(Locale.US, "%.1f×", roundedTenth)
        }
    }

    /**
     * Computes the horizontal anchor (in pixels, relative to the lens pill bar's left edge) for
     * the sliding zoom readout above the lens pills:
     * - Aligns directly over each optical pill center at its exact stop.
     * - Interpolates logarithmically between adjacent stops (matching multiplicative zoom).
     * - Slides smoothly toward the bar edge beyond the outermost stops (or across
     *   [singleLensTravelPx] on single-lens devices).
     */
    internal fun computeZoomIndicatorCenterPx(
        currentZoom: Float,
        system: CameraZoomSystem,
        pillCentersPx: List<Float>,
        barWidthPx: Float,
        singleLensTravelPx: Float = 48f
    ): Float {
        val lenses = system.lenses
        if (lenses.isEmpty() || pillCentersPx.size != lenses.size) return barWidthPx / 2f

        val minZ = system.minVirtualZoom.coerceAtLeast(0.05f)
        val maxZ = system.maxVirtualZoom.coerceAtLeast(minZ)
        val z = currentZoom.coerceIn(minZ, maxZ)

        if (lenses.size == 1) {
            val stop = lenses[0].virtualZoomFactor.coerceAtLeast(0.05f)
            val center = pillCentersPx[0]
            return when {
                z >= stop -> {
                    if (maxZ <= stop + 0.001f) center
                    else center + logFraction(z, stop, maxZ) * singleLensTravelPx
                }
                else -> {
                    if (stop <= minZ + 0.001f) center
                    else center - (1f - logFraction(z, minZ, stop)) * singleLensTravelPx
                }
            }
        }

        val firstStop = lenses.first().virtualZoomFactor.coerceAtLeast(0.05f)
        val lastStop = lenses.last().virtualZoomFactor.coerceAtLeast(0.05f)

        if (z <= firstStop) {
            return if (firstStop <= minZ + 0.001f) {
                pillCentersPx.first()
            } else {
                logFraction(z, minZ, firstStop) * pillCentersPx.first()
            }
        }
        if (z >= lastStop) {
            return if (maxZ <= lastStop + 0.001f) {
                pillCentersPx.last()
            } else {
                val tailPx = (barWidthPx - pillCentersPx.last()).coerceAtLeast(0f)
                pillCentersPx.last() + logFraction(z, lastStop, maxZ) * tailPx
            }
        }

        for (i in 0 until lenses.lastIndex) {
            val z0 = lenses[i].virtualZoomFactor.coerceAtLeast(0.05f)
            val z1 = lenses[i + 1].virtualZoomFactor.coerceAtLeast(z0)
            if (z <= z1) {
                val t = logFraction(z, z0, z1)
                return pillCentersPx[i] + t * (pillCentersPx[i + 1] - pillCentersPx[i])
            }
        }
        return pillCentersPx.last()
    }

    private fun logFraction(value: Float, start: Float, end: Float): Float {
        if (end <= start + 0.0001f) return 0f
        val num = ln((value.coerceIn(start, end) / start).toDouble())
        val den = ln((end / start).toDouble())
        return if (den <= 0.0) 0f else (num / den).toFloat().coerceIn(0f, 1f)
    }

    private fun resolveMainFocalLength(primary: DiscoveredBackCamera): Float? {
        if (primary.equiv35mmFocalLength != null) return primary.equiv35mmFocalLength
        // Among physical sub-cameras, the main wide lens is typically closest to 26mm equivalent
        return primary.physicalSubCameraEquiv35mm.minByOrNull { abs(it - 26f) }
    }

    private fun logicalTeleOption(
        primary: DiscoveredBackCamera,
        stop: Float,
        minNative: Float,
        maxNative: Float
    ): CameraLensOption = CameraLensOption(
        id = "logical:${primary.cameraId}:$stop",
        cameraId = primary.cameraId,
        label = formatZoomLabel(stop),
        roleLabel = "TELE",
        virtualZoomFactor = stop,
        targetNativeZoomRatio = stop.coerceIn(minNative, maxNative),
        isLogicalZoomStop = true,
        cameraMinNativeZoom = minNative,
        cameraMaxNativeZoom = maxNative,
        focalLength35mmEquiv = resolveMainFocalLength(primary)?.let { (it * stop).roundToInt() }
    )

    private fun selectPhysicalCameraWithHysteresis(
        physicalCameras: List<CameraLensOption>,
        currentCameraId: String?,
        virtualZoom: Float
    ): CameraLensOption {
        if (physicalCameras.size == 1) return physicalCameras.first()

        val currentIdx = physicalCameras.indexOfFirst { it.cameraId == currentCameraId }
        if (currentIdx != -1) {
            val current = physicalCameras[currentIdx]
            val lowerThreshold = if (currentIdx > 0) {
                current.virtualZoomFactor - HYSTERESIS_MARGIN
            } else {
                Float.NEGATIVE_INFINITY
            }
            val upperThreshold = if (currentIdx < physicalCameras.lastIndex) {
                physicalCameras[currentIdx + 1].virtualZoomFactor + HYSTERESIS_MARGIN
            } else {
                Float.POSITIVE_INFINITY
            }
            if (virtualZoom in lowerThreshold..upperThreshold) {
                return current
            }
        }

        // Pick the highest-factor camera whose base factor is <= virtualZoom (or the widest)
        return physicalCameras.lastOrNull { virtualZoom >= it.virtualZoomFactor - 0.02f }
            ?: physicalCameras.first()
    }

    private fun roundZoomStop(raw: Float): Float = (raw * 10f).roundToInt() / 10f

    private fun roundTeleStop(raw: Float): Float {
        return when {
            raw < 2.4f -> 2.0f
            raw < 3.6f -> 3.0f
            raw < 4.5f -> 4.0f
            raw < 6.5f -> 5.0f
            else -> raw.roundToInt().toFloat()
        }
    }
}

/**
 * Android CameraX + Camera2 bridge that inspects available back cameras and builds a [CameraZoomSystem]
 * and matching [CameraSelector] for any lens.
 */
object CameraLensDiscovery {

    @OptIn(ExperimentalCamera2Interop::class)
    fun discoverBackZoomSystem(
        context: Context,
        cameraProvider: ProcessCameraProvider
    ): CameraZoomSystem {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val availableInfos = cameraProvider.availableCameraInfos
        val defaultBackInfo = runCatching {
            CameraSelector.DEFAULT_BACK_CAMERA.filter(availableInfos).firstOrNull()
        }.getOrNull()
        val defaultBackId = defaultBackInfo?.let { runCatching { Camera2CameraInfo.from(it).cameraId }.getOrNull() }

        val discovered = mutableListOf<DiscoveredBackCamera>()

        availableInfos.forEach { info ->
            val cam2Info = runCatching { Camera2CameraInfo.from(info) }.getOrNull() ?: return@forEach
            val facing = cam2Info.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
            if (facing != CameraCharacteristics.LENS_FACING_BACK) return@forEach

            val cameraId = cam2Info.cameraId
            val zoomState = info.zoomState.value
            val minZoom = zoomState?.minZoomRatio ?: 1.0f
            val maxZoom = zoomState?.maxZoomRatio ?: 4.0f

            val focalLength = cam2Info
                .getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?.firstOrNull()
            val sensorSize = cam2Info
                .getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            val equiv35mm = CameraLensResolver.compute35mmEquivalent(
                focalLengthMm = focalLength,
                sensorWidthMm = sensorSize?.width,
                sensorHeightMm = sensorSize?.height
            )

            val subEquivs = mutableListOf<Float>()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && cameraManager != null) {
                runCatching {
                    val chars = cameraManager.getCameraCharacteristics(cameraId)
                    chars.physicalCameraIds.forEach { physId ->
                        runCatching {
                            val physChars = cameraManager.getCameraCharacteristics(physId)
                            val physFocal = physChars
                                .get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                                ?.firstOrNull()
                            val physSensor = physChars
                                .get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
                            CameraLensResolver.compute35mmEquivalent(
                                focalLengthMm = physFocal,
                                sensorWidthMm = physSensor?.width,
                                sensorHeightMm = physSensor?.height
                            )?.let { subEquivs += it }
                        }
                    }
                }
            }

            discovered += DiscoveredBackCamera(
                cameraId = cameraId,
                isPrimaryBack = (cameraId == defaultBackId) || (defaultBackId == null && discovered.isEmpty()),
                minZoomRatio = minZoom,
                maxZoomRatio = maxZoom,
                equiv35mmFocalLength = equiv35mm,
                physicalSubCameraEquiv35mm = subEquivs,
                physicalFocalLengthMm = focalLength
            )
        }

        return CameraLensResolver.buildZoomSystem(discovered)
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun selectorForCameraId(cameraId: String?): CameraSelector {
        if (cameraId == null) return CameraSelector.DEFAULT_BACK_CAMERA
        return CameraSelector.Builder()
            .addCameraFilter { cameraInfos ->
                // A discrete lens uses its own native zoom range. Never silently feed it
                // to the default camera if this lens is unavailable.
                cameraInfos.filter { info ->
                    runCatching { Camera2CameraInfo.from(info).cameraId == cameraId }.getOrDefault(false)
                }
            }
            .build()
    }
}
