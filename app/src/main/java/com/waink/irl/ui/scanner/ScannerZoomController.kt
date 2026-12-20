package com.waink.irl.ui.scanner

import com.waink.irl.data.recognition.LiveVehicleTracker
import java.util.concurrent.Future
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class ZoomHud(
    val system: CameraZoomSystem = CameraZoomSystem.FALLBACK_SINGLE_LENS,
    val lens: CameraLensOption = system.defaultLens,
    val tenths: Int = (lens.virtualZoomFactor * 10).roundToInt()
) {
    // Keep the initial effect key stable when discovery identifies the default camera.
    val cameraOverride: String? get() = lens.cameraId.takeUnless { it == system.defaultLens.cameraId }
}

/**
 * Main-thread zoom state. Input accumulates immediately, while camera submissions use the
 * newest target at the next display frame. A callback belongs to one binding, even if a
 * later binding uses the same camera ID.
 */
internal class ScannerZoomController(
    private val postFrame: ((uptimeMs: Long) -> Unit) -> Unit,
    private val onHudChanged: (ZoomHud) -> Unit,
    private val onPreviewChanged: (version: Long, significant: Boolean) -> Unit,
    private val minSubmitIntervalMs: Long = 0L
) {
    private class Binding(
        val id: String?,
        val range: ClosedFloatingPointRange<Float>?,
        val preview: (Float) -> Unit,
        val submit: (Float) -> Future<*>
    ) {
        var scheduled = false
        var last: Submission? = null
        var desiredRatio = 1f
    }

    private data class Submission(
        val version: Long,
        val ratio: Float,
        val request: Future<*>,
        val timeMs: Long
    )

    private var binding: Binding? = null
    private var hud = ZoomHud()
    val system: CameraZoomSystem? get() = hud.system.takeIf { discovered }
    private var discovered = false
    private var target = hud.lens.asTarget()
    private var lastNotifiedZoom = target.displayVirtualZoom
    private var version = 0L

    // Only these values are read on the analysis executor.
    @Volatile private var submitted: Submission? = null
    @Volatile private var pauseAnalysisUntil = 0L
    @Volatile var activeLens: CameraLensOption = hud.lens
        private set

    val hasMatchingCamera: Boolean
        get() = binding?.let { it.id == target.cameraIdToBind } == true

    fun discover(system: CameraZoomSystem) {
        if (discovered) return
        discovered = true
        hud = ZoomHud(system)
        activeLens = hud.lens
        target = hud.lens.asTarget()
        lastNotifiedZoom = target.displayVirtualZoom
        onHudChanged(hud)
    }

    fun bind(
        id: String?,
        range: ClosedFloatingPointRange<Float>?,
        preview: (Float) -> Unit = {},
        submit: (Float) -> Future<*>
    ) {
        submitted = null
        binding = Binding(id, range, preview, submit)
        schedule()
    }

    fun unbind() {
        binding = null
        submitted = null
    }

    fun reapply() {
        // CameraX resets zoom when the lifecycle stops, even if the use cases stay bound.
        binding?.last = null
        submitted = null
        schedule()
    }

    fun selectDefaultLens() = selectLens(hud.system.defaultLens)

    fun selectLens(lens: CameraLensOption) {
        val significant = lens.id != target.activeLens.id ||
            abs(target.displayVirtualZoom - lens.virtualZoomFactor) >= 0.15f
        lastNotifiedZoom = lens.virtualZoomFactor
        update(lens.asTarget(), significant)
    }

    fun pinch(factor: Float, uptimeMs: Long): Boolean {
        if (!discovered || !factor.isFinite() || factor <= 0f || factor == 1f) return false
        val next = CameraLensResolver.resolveZoom(
            hud.system, target.activeLens, target.displayVirtualZoom * factor
        )
        if (next == target) return false

        val zoom = next.displayVirtualZoom
        val significant = next.cameraIdToBind != target.cameraIdToBind ||
            max(zoom, lastNotifiedZoom) / min(zoom, lastNotifiedZoom) >= 1.30f
        if (significant) lastNotifiedZoom = zoom
        // Resume if the user rests both fingers on the screen. No timer drives camera updates.
        pauseAnalysisUntil = uptimeMs + PINCH_IDLE_MS
        update(next, significant)
        return true
    }

    fun endPinch() {
        pauseAnalysisUntil = 0L
    }

    fun analysisVersion(uptimeMs: Long): Long? {
        val frame = submitted ?: return null
        if (uptimeMs < pauseAnalysisUntil) return null
        // Drop old frames while the request propagates. Only analysis checks completion,
        // and a missing acknowledgement must never leave the tracker suspended.
        if (!frame.request.isDone && uptimeMs - frame.timeMs < LiveVehicleTracker.LENS_SETTLE_MS) return null
        return frame.version
    }

    private fun update(next: ResolvedZoomTarget, significant: Boolean) {
        if (next == target) return
        submitted = null
        target = next
        activeLens = next.activeLens
        val tenths = (next.displayVirtualZoom * 10).roundToInt()
        if (next.activeLens != hud.lens || tenths != hud.tenths) {
            hud = ZoomHud(hud.system, next.activeLens, tenths)
            onHudChanged(hud)
        }
        version++
        schedule()
        onPreviewChanged(version, significant)
    }

    private fun schedule() {
        val current = binding ?: return
        if (current.id != target.cameraIdToBind) return
        current.desiredRatio = current.range?.let { target.nativeZoomRatio.coerceIn(it) } ?: target.nativeZoomRatio
        // The GL thread can redraw an existing frame immediately. Hardware stays camera-paced.
        current.preview(current.desiredRatio)
        if (current.scheduled) return
        current.scheduled = true
        postFrame { now -> dispatchScheduled(current, now) }
    }

    private fun dispatchScheduled(current: Binding, now: Long) {
        if (binding !== current || current.id != target.cameraIdToBind) {
            current.scheduled = false
            return
        }
        val last = current.last
        val ratio = current.desiredRatio
        if (last != null && ratio == last.ratio) {
            current.scheduled = false
            val next = last.copy(version = version)
            current.last = next
            submitted = next
            return
        }
        // On 120 Hz displays, pace hardware setZoomRatio calls closer to camera frame cadence
        // (~40 Hz) so the Camera2 HAL queue stays shallow during rapid pinches & reversals,
        // while keeping the latest target scheduled so the final value is never dropped.
        if (minSubmitIntervalMs > 0L && last != null && now > last.timeMs &&
            (now - last.timeMs) < minSubmitIntervalMs
        ) {
            postFrame { nextNow -> dispatchScheduled(current, nextNow) }
            return
        }
        current.scheduled = false
        val next = Submission(version, ratio, current.submit(ratio), now)
        current.last = next
        submitted = next
    }

    private fun CameraLensOption.asTarget() =
        ResolvedZoomTarget(this, cameraId, targetNativeZoomRatio, virtualZoomFactor)

    private companion object {
        const val PINCH_IDLE_MS = 80L
    }
}
