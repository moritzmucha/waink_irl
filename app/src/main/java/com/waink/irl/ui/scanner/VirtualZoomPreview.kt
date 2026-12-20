package com.waink.irl.ui.scanner

import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraInfo
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import com.waink.irl.data.location.GeoTag
import com.waink.irl.data.recognition.ImageCaptureExifMetadata
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Lock-free holder updated from Camera2 `onCaptureCompleted` on the camera callback thread and
 * snapshotted on the `ImageAnalysis` thread so live-saved frames record real optical EXIF tags.
 */
internal class LiveOpticalMetadata {
    @Volatile var focalLengthMm: Float? = null
    @Volatile var fNumber: Float? = null
    @Volatile var exposureTimeNs: Long? = null
    @Volatile var isoSensitivity: Int? = null
    @Volatile var zoomRatio: Float? = null

    fun updateFrom(result: TotalCaptureResult, activeZoomRatio: Float?) {
        result.get(CaptureResult.LENS_FOCAL_LENGTH)?.takeIf { it.isFinite() && it > 0f }?.let {
            focalLengthMm = it
        }
        result.get(CaptureResult.LENS_APERTURE)?.takeIf { it.isFinite() && it > 0f }?.let {
            fNumber = it
        }
        result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.takeIf { it > 0L }?.let {
            exposureTimeNs = it
        }
        result.get(CaptureResult.SENSOR_SENSITIVITY)?.takeIf { it > 0 }?.let {
            isoSensitivity = it
        }
        if (activeZoomRatio != null && activeZoomRatio.isFinite() && activeZoomRatio > 0f) {
            zoomRatio = activeZoomRatio
        }
    }

    fun snapshot(
        capturedAtEpochMs: Long,
        activeLens: CameraLensOption?,
        geoTag: GeoTag? = null
    ): ImageCaptureExifMetadata {
        val focal = focalLengthMm ?: activeLens?.physicalFocalLengthMm
        val baseNativeZoom = (activeLens?.targetNativeZoomRatio ?: 1f).coerceAtLeast(0.01f)
        val digitalZoom = zoomRatio
            ?.let { it / baseNativeZoom }
            ?.takeIf { it.isFinite() && it > 1.005f }
        return ImageCaptureExifMetadata(
            capturedAtEpochMs = capturedAtEpochMs,
            focalLengthMm = focal,
            focalLength35mmEquiv = activeLens?.focalLength35mmEquiv,
            fNumber = fNumber,
            exposureTimeNs = exposureTimeNs,
            isoSensitivity = isoSensitivity,
            digitalZoomRatio = digitalZoom,
            geoTag = geoTag
        )
    }

    companion object {
        internal fun extractZoomRatio(
            result: TotalCaptureResult,
            sensor: Rect?,
            usesZoomRatio: Boolean
        ): Float? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && usesZoomRatio) {
                return result.get(CaptureResult.CONTROL_ZOOM_RATIO)
            }
            // CameraX uses a centered sensor crop on cameras without zoomRatio.
            val crop = result.get(CaptureResult.SCALER_CROP_REGION) ?: return null
            if (sensor == null || crop.isEmpty) return null
            return min(sensor.width().toFloat() / crop.width(), sensor.height().toFloat() / crop.height())
        }

        @OptIn(ExperimentalCamera2Interop::class)
        internal fun attachMetadataCallback(
            builder: Preview.Builder,
            camera: CameraInfo,
            opticalMetadata: LiveOpticalMetadata
        ) {
            val info = Camera2CameraInfo.from(camera)
            val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val usesZoomRatio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                info.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null
            Camera2Interop.Extender(builder).setSessionCaptureCallback(
                object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        val ratio = extractZoomRatio(result, sensor, usesZoomRatio)
                        opticalMetadata.updateFrom(result, ratio)
                    }
                }
            )
        }
    }
}

/**
 * A single binding's preview-only effect. The GL thread owns texture updates, GPU wide-frame
 * snapshots, and gesture redraws so the crop and the frame it compensates reach the screen
 * together without pinch-in-and-out rebounds.
 */
internal class VirtualZoomPreview(
    private val onFailure: (Throwable) -> Unit
) : SurfaceProcessor, AutoCloseable {
    private val thread = HandlerThread("ZoomPreview").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    val effect = object : CameraEffect(PREVIEW, executor, this@VirtualZoomPreview, { onFailure(it) }) {}

    private val zoom = PreviewFrameZoom()
    private val textureMatrix = FloatArray(16)
    private val outputMatrix = FloatArray(16)
    private var renderer: ZoomPreviewRenderer? = null
    private var output: SurfaceOutput? = null
    private var input: SurfaceTexture? = null
    private var textureId = 0
    private var inputCount = 0
    private var closing = false
    private var failed = false
    private var retryAtMs: Long? = null
    private val retryDraw = Runnable {
        retryAtMs = null
        draw()
    }
    @Volatile private var desiredZoom = 1f
    private val redrawQueued = AtomicBoolean()
    private val redraw = Runnable {
        redrawQueued.set(false)
        draw()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun configure(
        builder: Preview.Builder,
        camera: CameraInfo,
        opticalMetadata: LiveOpticalMetadata? = null
    ) {
        val info = Camera2CameraInfo.from(camera)
        val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        val usesZoomRatio = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            info.getCameraCharacteristic(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null
        Camera2Interop.Extender(builder).setSessionCaptureCallback(
            object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    val ratio = LiveOpticalMetadata.extractZoomRatio(result, sensor, usesZoomRatio)
                    opticalMetadata?.updateFrom(result, ratio)
                    val time = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
                    val activeRatio = ratio ?: return
                    handler.post {
                        if (!closing && zoom.onResult(time, activeRatio)) draw()
                    }
                }
            }
        )
    }

    /** Redraw the held texture even between camera frames. Never enqueue a camera request here. */
    fun setTarget(ratio: Float) {
        desiredZoom = ratio
        if (redrawQueued.compareAndSet(false, true)) handler.post(redraw)
    }

    private fun gl(): ZoomPreviewRenderer {
        renderer?.let { return it }
        val created = ZoomPreviewRenderer()
        renderer = created
        created.initialize()
        return created
    }

    override fun onInputSurface(request: SurfaceRequest) {
        if (closing || failed) {
            request.willNotProvideSurface()
            return
        }
        var texture: SurfaceTexture? = null
        var surface: Surface? = null
        try {
            val name = gl().createTexture()
            texture = SurfaceTexture(name)
            texture.setDefaultBufferSize(request.resolution.width, request.resolution.height)
            surface = Surface(texture)
            texture.setOnFrameAvailableListener({ frame ->
                if (!closing && !failed && frame === input) consume(frame)
            }, handler)
            request.provideSurface(surface, executor) {
                if (input === texture) {
                    input = null
                    resetTexture()
                }
                texture.setOnFrameAvailableListener(null)
                texture.release()
                surface.release()
                renderer?.deleteTexture(name)
                inputCount--
                releaseIfIdle()
            }
            // Both callbacks run on this handler. Count only successfully provided inputs.
            inputCount++
            input = texture
            textureId = name
            resetTexture()
        } catch (error: RuntimeException) {
            surface?.release()
            texture?.release()
            request.willNotProvideSurface()
            fail(error)
        }
    }

    override fun onOutputSurface(surfaceOutput: SurfaceOutput) {
        if (closing || failed) {
            surfaceOutput.close()
            return
        }
        try {
            closeOutput()
            output = surfaceOutput
            val surface = surfaceOutput.getSurface(executor) {
                if (output === surfaceOutput) closeOutput()
            }
            val size = surfaceOutput.size
            if (!gl().setWindow(surface, size.width, size.height)) closeOutput()
        } catch (error: RuntimeException) {
            fail(error)
        }
    }

    private fun resetTexture() {
        cancelRetry()
        zoom.clearFrames()
    }

    private fun cancelRetry() {
        if (retryAtMs == null) return
        handler.removeCallbacks(retryDraw)
        retryAtMs = null
    }

    private fun consume(frame: SurfaceTexture) {
        try {
            val now = SystemClock.uptimeMillis()
            zoom.setTarget(desiredZoom, now)
            val destination = output
            if (destination != null && zoom.shouldCaptureSnapshotBeforeFrame(now)) {
                destination.updateTransformMatrix(outputMatrix, textureMatrix)
                if (gl().captureSnapshot(textureId, outputMatrix)) {
                    zoom.onSnapshotCaptured(now)
                }
            }
            frame.updateTexImage()
            frame.getTransformMatrix(textureMatrix)
            zoom.onFrame(frame.timestamp)
            draw()
        } catch (error: RuntimeException) {
            fail(error)
        }
    }

    private fun draw() {
        val destination = output ?: return
        if (closing || failed || !zoom.hasFrame) return
        val now = SystemClock.uptimeMillis()
        zoom.setTarget(desiredZoom, now)

        when (val plan = zoom.planDraw(now)) {
            PreviewDrawPlan.Skip -> Unit

            is PreviewDrawPlan.Defer -> {
                scheduleRetry(plan.retryAtMs)
            }

            is PreviewDrawPlan.DrawLive -> {
                cancelRetry()
                try {
                    destination.updateTransformMatrix(outputMatrix, textureMatrix)
                    if (gl().draw(textureId, outputMatrix, plan.scale)) {
                        zoom.onPresented(plan)
                    } else {
                        closeOutput()
                    }
                } catch (error: RuntimeException) {
                    fail(error)
                }
            }

            is PreviewDrawPlan.DrawSnapshot -> {
                try {
                    if (gl().drawSnapshot(plan.scale)) {
                        zoom.onPresented(plan)
                        // Keep a safety timer scheduled at the exact hold deadline so if no wider
                        // live frame ever arrives, draw() re-evaluates and resumes live video.
                        scheduleRetry(plan.holdDeadlineMs)
                    } else {
                        closeOutput()
                    }
                } catch (error: RuntimeException) {
                    fail(error)
                }
            }
        }
    }

    private fun scheduleRetry(deadlineMs: Long) {
        if (retryAtMs == deadlineMs) return
        cancelRetry()
        retryAtMs = deadlineMs
        handler.postAtTime(retryDraw, deadlineMs)
    }

    private fun fail(error: Throwable) {
        if (closing || failed) return
        failed = true
        onFailure(error)
    }

    private fun closeOutput() {
        val old = output ?: return
        cancelRetry()
        zoom.clearPresentation()
        output = null
        try {
            renderer?.clearWindow()
        } catch (error: RuntimeException) {
            fail(error)
        } finally {
            old.close()
        }
    }

    override fun close() {
        handler.post {
            closing = true
            closeOutput()
            releaseIfIdle()
        }
    }

    // CameraX owns the input Surface until its provideSurface callback fires.
    private fun releaseIfIdle() {
        if (!closing || inputCount != 0) return
        renderer?.release()
        renderer = null
        thread.quitSafely()
    }
}
