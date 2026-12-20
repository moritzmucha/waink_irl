package com.waink.irl.ui.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CompletableFuture
import kotlin.math.pow

class ScannerZoomControllerTest {
    private val frames = mutableListOf<(Long) -> Unit>()
    private val labels = mutableListOf<ZoomHud>()
    private val notifications = mutableListOf<Boolean>()
    private val ratios = mutableListOf<Float>()
    private val zoom = ScannerZoomController(
        postFrame = { frames.add(it) },
        onHudChanged = { labels.add(it) },
        onPreviewChanged = { _, significant -> notifications.add(significant) }
    )
    private val wide = DiscoveredBackCamera("wide", true, 1f, 6f, 26f)
    private val tele = DiscoveredBackCamera("tele", false, 1f, 5f, 78f)

    private fun MutableList<Float>.record(ratio: Float): CompletableFuture<Unit> {
        add(ratio)
        return CompletableFuture.completedFuture(Unit)
    }

    private fun start(discrete: Boolean = false) {
        zoom.discover(CameraLensResolver.buildZoomSystem(if (discrete) listOf(wide, tele) else listOf(wide)))
        zoom.bind("wide", 1f..6f) { ratios.record(it) }
        frame()
        assertEquals(listOf(1f), ratios)
    }

    private fun frame(now: Long = 0L) {
        val callbacks = frames.toList()
        frames.clear()
        callbacks.forEach { it(now) }
    }

    @Test
    fun virtualPreviewReceivesEachTargetBeforeHardwareAndNeverSyncsOnRelease() {
        val targets = mutableListOf<Float>()
        zoom.discover(CameraLensResolver.buildZoomSystem(listOf(wide, tele)))
        zoom.bind("wide", 1f..3f, preview = { targets.add(it) }) { ratios.record(it) }
        frame()
        zoom.pinch(1.5f, 10)
        zoom.pinch(2f, 12)
        zoom.pinch(0.5f, 14)
        assertEquals(listOf(1f, 1.5f, 3f, 1.5f), targets)
        assertEquals(listOf(1f), ratios)
        frame()
        assertEquals(listOf(1f, 1.5f), ratios)
        zoom.endPinch()
        assertTrue(frames.isEmpty())
        assertEquals(4, targets.size)

        zoom.pinch(2.2f, 20)
        zoom.pinch(1.2f, 24)
        assertEquals(4, targets.size)
        zoom.unbind()
        val teleTargets = mutableListOf<Float>()
        zoom.bind("tele", 1f..5f, preview = { teleTargets.add(it) }) { ratios.record(it) }
        assertEquals(1.32f, teleTargets.single(), 0.0001f)
    }

    @Test
    fun tinyMovementsAccumulateWithoutRecomposingTheHudOnEveryEvent() {
        start()
        repeat(240) { zoom.pinch(1.0004f, it.toLong()) }
        assertEquals(1, frames.size)
        assertEquals(listOf(10, 11), labels.map { it.tenths })
        frame()
        assertEquals(2, ratios.size)
        assertEquals(1.0004f.pow(240), ratios.last(), 1e-5f)
        assertFalse(notifications.any { it })
    }

    @Test
    fun continuousUpdatesDoNotWaitForAcknowledgementOrRelease() {
        start()
        zoom.pinch(1.5f, 0)
        frame()
        zoom.pinch(2f, 10)
        zoom.pinch(0.75f, 11)
        frame()
        assertEquals(listOf(1f, 1.5f, 2.25f), ratios)
        zoom.pinch(0.5f, 20)
        zoom.endPinch()
        assertEquals(1, frames.size)
        frame()
        assertEquals(1.125f, ratios.last(), 0.0001f)
        assertTrue(frames.isEmpty())
        assertEquals(listOf(true, true, true, true), notifications)
    }

    @Test
    fun invalidStationaryAndClampedInputDoesNotSuspendAnalysisOrResubmitZoom() {
        start()
        for (factor in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, 1f, 0.99f)) {
            assertFalse(zoom.pinch(factor, 10))
        }
        assertTrue(frames.isEmpty())
        assertEquals(0L, zoom.analysisVersion(10))
        zoom.pinch(7f, 20)
        frame()
        zoom.endPinch()
        assertFalse(zoom.pinch(1.1f, 30))
        assertEquals(1L, zoom.analysisVersion(30))
        assertEquals(listOf(1f, 6f), ratios)
        assertTrue(frames.isEmpty())
    }

    @Test
    fun lensSwitchKeepsNewRatioOffOutgoingCameraAndUsesLatestTargetWhenBound() {
        start(discrete = true)
        zoom.pinch(2f, 1)
        zoom.pinch(1.6f, 2)
        assertFalse(zoom.hasMatchingCamera)
        assertEquals("tele", labels.last().cameraOverride)
        frame()
        assertEquals(listOf(1f), ratios)
        zoom.unbind()
        zoom.pinch(1.5f, 3)
        val teleRatios = mutableListOf<Float>()
        zoom.bind("tele", 1f..5f) { teleRatios.record(it) }
        zoom.pinch(1.25f, 4)
        frame()
        assertTrue(zoom.hasMatchingCamera)
        assertEquals(2f, teleRatios.single(), 1e-5f)
        zoom.selectDefaultLens()
        frame()
        assertNull(labels.last().cameraOverride)
        assertEquals(1, teleRatios.size)
        assertNull(zoom.analysisVersion(100))
    }

    @Test
    fun reversingLensSwitchBeforeRecompositionKeepsOriginalBinding() {
        start(discrete = true)
        zoom.pinch(3.2f, 1)
        zoom.pinch(0.5f, 2)
        frame()
        assertTrue(zoom.hasMatchingCamera)
        assertEquals(listOf(1f, 1.6f), ratios)
    }

    @Test
    fun staleCallbackCannotWriteToDetachedOrReplacementCamera() {
        start()
        zoom.pinch(2f, 10)
        zoom.unbind()
        assertNull(zoom.analysisVersion(200))
        val newRatios = mutableListOf<Float>()
        zoom.bind("wide", 1f..4f) { newRatios.record(it) }
        frame()
        assertEquals(listOf(1f), ratios)
        assertEquals(listOf(2f), newRatios)
        zoom.pinch(3f, 20)
        frame()
        zoom.pinch(0.8f, 30)
        frame()
        assertEquals(listOf(2f, 4f), newRatios)
        zoom.reapply()
        frame()
        assertEquals(listOf(2f, 4f, 4f), newRatios)
    }

    @Test
    fun analysisResumesOnFirstLiftOrStationaryHoldWithCurrentVersionOnly() {
        start()
        zoom.pinch(1.05f, 100)
        frame()
        assertNull(zoom.analysisVersion(110))
        zoom.endPinch()
        assertEquals(1L, zoom.analysisVersion(111))
        zoom.pinch(1.05f, 120)
        assertNull(zoom.analysisVersion(300))
        frame()
        assertEquals(2L, zoom.analysisVersion(301))
        assertTrue(frames.isEmpty())
    }

    @Test
    fun pendingCameraRequestsOnlyAffectAnalysisAndExpireIfNeverAcknowledged() {
        start()
        val requests = mutableListOf<CompletableFuture<Unit>>()
        zoom.bind("wide", 1f..6f) { CompletableFuture<Unit>().also(requests::add) }
        frame(100)
        zoom.pinch(1.1f, 120)
        frame(130)
        zoom.endPinch()
        assertEquals(2, requests.size)
        requests.first().complete(Unit)
        assertNull(zoom.analysisVersion(140))
        requests.last().complete(Unit)
        assertEquals(1L, zoom.analysisVersion(150))
        zoom.pinch(1.2f, 200)
        frame(220)
        assertNull(zoom.analysisVersion(320))
        assertEquals(2L, zoom.analysisVersion(1000))
        assertEquals(3, requests.size)
    }

    @Test
    fun lensChipOverridesPendingPinchAndDeduplicatesTheInitialStop() {
        start()
        zoom.pinch(1.2f, 10)
        zoom.selectDefaultLens()
        frame()
        assertEquals(listOf(1f), ratios)
        assertEquals(10, labels.last().tenths)
        zoom.selectLens(labels.last().system.lenses.first { it.virtualZoomFactor == 2f })
        frame()
        assertEquals(listOf(1f, 2f), ratios)
        assertTrue(notifications.last())
    }

    @Test
    fun minSubmitIntervalPacesRapid120HzPinchesWhileDeliveringFinalTarget() {
        val pacedFrames = mutableListOf<(Long) -> Unit>()
        val pacedRatios = mutableListOf<Float>()
        val previewTargets = mutableListOf<Float>()
        val pacedZoom = ScannerZoomController(
            postFrame = { pacedFrames.add(it) },
            onHudChanged = {},
            onPreviewChanged = { _, _ -> },
            minSubmitIntervalMs = 24L
        )
        fun tick(now: Long) {
            val cbs = pacedFrames.toList()
            pacedFrames.clear()
            cbs.forEach { it(now) }
        }

        pacedZoom.discover(CameraLensResolver.buildZoomSystem(listOf(wide)))
        pacedZoom.bind("wide", 1f..6f, preview = { previewTargets.add(it) }) { pacedRatios.record(it) }
        tick(100L)
        assertEquals(listOf(1f), pacedRatios)

        // Rapid 120 Hz pinch frames (8ms apart): preview gets every target immediately,
        // while hardware submits at most once per 24ms and always delivers the final value.
        pacedZoom.pinch(1.5f, 108L)
        tick(108L) // 8ms since 100ms -> defers hardware submit, re-schedules next frame
        assertEquals(listOf(1f), pacedRatios)

        pacedZoom.pinch(2.0f, 116L) // now 3.0x
        tick(116L) // 16ms since 100ms -> still defers
        assertEquals(listOf(1f), pacedRatios)

        pacedZoom.pinch(0.5f, 120L) // fast reversal to 1.5x before 24ms elapsed!
        tick(124L) // 24ms since 100ms -> submits 1.5x cleanly (3.0x peak never even hit Camera2!)
        assertEquals(listOf(1f, 1.5f), pacedRatios)
        assertEquals(listOf(1f, 1.5f, 3f, 1.5f), previewTargets)
        assertTrue(pacedFrames.isEmpty())
    }
}
