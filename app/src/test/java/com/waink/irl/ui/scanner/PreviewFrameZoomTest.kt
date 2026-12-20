package com.waink.irl.ui.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewFrameZoomTest {
    private val zoom = PreviewFrameZoom()

    private fun deliverLiveFrame(timestamp: Long, appliedZoom: Float, nowMs: Long): Boolean {
        val snapNeeded = zoom.shouldCaptureSnapshotBeforeFrame(nowMs)
        if (snapNeeded) zoom.onSnapshotCaptured(nowMs)
        zoom.onResult(timestamp, appliedZoom)
        zoom.onFrame(timestamp)
        return snapNeeded
    }

    private fun drawAndPresent(nowMs: Long): PreviewDrawPlan {
        val plan = zoom.planDraw(nowMs)
        zoom.onPresented(plan)
        return plan
    }

    @Test
    fun fastPinchInAndOut_uncropsSmoothlyFromSnapshotAndSuppressesLongOvershootDrain() {
        // Initial steady 1x live frame
        deliverLiveFrame(1L, 1f, nowMs = 0L)
        zoom.setTarget(1f, nowMs = 0L)
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(0L))

        // Fast pinch IN: 1x -> 3x over 0..100ms while camera is still at 1x
        zoom.setTarget(3f, nowMs = 80L)
        assertEquals(PreviewDrawPlan.DrawLive(3f), drawAndPresent(80L))

        // First tighter camera frame (1.5x) arrives at t=120ms -> snapshots 1.0x before overwrite
        assertTrue(deliverLiveFrame(2L, 1.5f, nowMs = 120L))
        assertEquals(PreviewDrawPlan.DrawLive(2f), drawAndPresent(120L))

        // User rapidly reverses OUT: 3x -> 1.8x -> 1.2x -> 1.0x
        zoom.setTarget(1.8f, nowMs = 135L)
        // Live 1.5x is still <= 1.8x -> stays live at 1.2x crop
        val live18 = drawAndPresent(135L)
        assertTrue(live18 is PreviewDrawPlan.DrawLive)
        assertEquals(1.2f, (live18 as PreviewDrawPlan.DrawLive).scale, 0.0001f)

        zoom.setTarget(1.2f, nowMs = 150L)
        // Target (1.2x) dropped below live (1.5x) -> switches smoothly to 1.0x snapshot at 1.2x
        val snap12 = drawAndPresent(150L)
        assertTrue(snap12 is PreviewDrawPlan.DrawSnapshot)
        assertEquals(1.2f, (snap12 as PreviewDrawPlan.DrawSnapshot).scale, 0.0001f)

        zoom.setTarget(1f, nowMs = 170L)
        val snap10 = drawAndPresent(170L)
        assertTrue(snap10 is PreviewDrawPlan.DrawSnapshot)
        assertEquals(1f, (snap10 as PreviewDrawPlan.DrawSnapshot).scale, 0.0001f)

        // Stale queued peak frames (2.2x, 3.0x, 2.0x) drain over 200..480ms (well past 200ms!)
        // None of them may overwrite the 1.0x snapshot or rebound onto screen!
        assertFalse(deliverLiveFrame(3L, 2.2f, nowMs = 240L))
        assertTrue(drawAndPresent(240L) is PreviewDrawPlan.DrawSnapshot)

        assertFalse(deliverLiveFrame(4L, 3.0f, nowMs = 360L))
        assertTrue(drawAndPresent(360L) is PreviewDrawPlan.DrawSnapshot)

        assertFalse(deliverLiveFrame(5L, 2.0f, nowMs = 480L))
        assertTrue(drawAndPresent(480L) is PreviewDrawPlan.DrawSnapshot)

        // Real 1.0x frame exits ISP at t=540ms -> immediately resumes live stream at 1.0x
        deliverLiveFrame(6L, 1.0f, nowMs = 540L)
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(540L))
    }

    @Test
    fun settledZoomOut_usesMonotonicLiveFramesAfterSnapshotExpires() {
        deliverLiveFrame(1L, 1f, nowMs = 0L)
        zoom.setTarget(3f, nowMs = 10L)
        drawAndPresent(10L)

        // Snapshot captured at t=100ms, user settles at 3x for > 1 second
        assertTrue(deliverLiveFrame(2L, 3f, nowMs = 100L))
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(100L))

        // At t=1200ms (> SNAPSHOT_MAX_AGE_MS), user zooms out 3x -> 1x: uses live frames directly
        zoom.setTarget(1f, nowMs = 1_200L)
        deliverLiveFrame(3L, 2.2f, nowMs = 1_250L)
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(1_250L))

        deliverLiveFrame(4L, 1.0f, nowMs = 1_320L)
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(1_320L))
    }

    @Test
    fun overshootWithoutSnapshot_holdsMonotonicallyAndReleasesAtMaxHoldDeadline() {
        deliverLiveFrame(1L, 1f, nowMs = 0L)
        zoom.setTarget(2f, nowMs = 0L)
        drawAndPresent(0L)

        // User reverses back to 1x before any snapshot was taken
        zoom.setTarget(1f, nowMs = 50L)
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(50L))

        // Stale 2.0x frame arrives without a snapshot -> deferred rather than rebounding to 2x
        zoom.onResult(2L, 2f)
        zoom.onFrame(2L)
        val deferred = zoom.planDraw(nowMs = 120L)
        assertTrue(deferred is PreviewDrawPlan.Defer)
        val deadline = (deferred as PreviewDrawPlan.Defer).retryAtMs
        assertEquals(120L + PreviewFrameZoom.MAX_HOLD_MS, deadline)

        // Subsequent stale frames share the same hold deadline (cannot freeze indefinitely)
        zoom.onResult(3L, 2f)
        zoom.onFrame(3L)
        assertEquals(PreviewDrawPlan.Defer(deadline), zoom.planDraw(nowMs = deadline - 1L))
        assertEquals(PreviewDrawPlan.DrawLive(1f), drawAndPresent(deadline))
    }

    @Test
    fun onlyTheResultForTheVisibleFrameCanReduceCompensation() {
        zoom.onResult(10, 1f)
        zoom.onFrame(10)
        zoom.setTarget(2f, 0L)
        assertEquals(2f, zoom.scale, 0f)

        // Metadata for the final request can arrive before earlier images are presented.
        zoom.onResult(30, 2f)
        zoom.onResult(20, 1.5f)
        assertEquals(2f, zoom.scale, 0f)
        zoom.onFrame(20)
        assertEquals(2f, zoom.scale * 1.5f, 0.0001f)
        zoom.onFrame(30)
        assertEquals(1f, zoom.scale, 0f)
    }

    @Test
    fun lateResultsCanOnlyRedrawTheCurrentTexture() {
        zoom.setTarget(2f, 0L)
        zoom.onFrame(10)
        assertEquals(1f, zoom.scale, 0f)
        assertTrue(zoom.onResult(10, 1f))
        assertEquals(2f, zoom.scale, 0f)
        zoom.onFrame(30)
        assertFalse(zoom.onResult(20, 1.5f))
        assertFalse(zoom.hasMatch)
        assertEquals(1f, zoom.scale, 0f)
        assertTrue(zoom.onResult(30, 2f))
        assertEquals(1f, zoom.scale, 0f)
    }

    @Test
    fun missingOrInvalidFeedbackCannotDoubleZoomAFrame() {
        zoom.setTarget(2f, 0L)
        zoom.onResult(10, 1f)
        zoom.onFrame(10)
        zoom.onFrame(20)
        for (invalid in listOf(Float.NaN, 0f, Float.POSITIVE_INFINITY, -1f)) {
            assertFalse(zoom.onResult(20, invalid))
        }
        assertFalse(zoom.hasMatch)
        assertEquals(1f, zoom.scale, 0f)
        zoom.onFrame(0)
        assertFalse(zoom.onResult(0, 1f))
        assertEquals(1f, zoom.scale, 0f)
    }

    @Test
    fun reversalsUncropOnlyAvailablePixelsAndDoNotDisableFutureCorrections() {
        zoom.onResult(1, 1f)
        zoom.onFrame(1)
        zoom.setTarget(2f, 0L)
        assertEquals(2f, zoom.scale, 0f)
        zoom.setTarget(1.4f, 10L)
        assertEquals(1.4f, zoom.scale, 0f)
        zoom.setTarget(1f, 20L)
        assertEquals(1f, zoom.scale, 0f)
        zoom.onResult(2, 1.4f)
        zoom.onFrame(2)
        assertEquals(1f, zoom.scale, 0f)
        zoom.onResult(3, 0.8f)
        zoom.onFrame(3)
        assertEquals(1.25f, zoom.scale, 0.0001f)
    }

    @Test
    fun replacingTheInputClearsTheHeldFrameSnapshotAndUnpairedResults() {
        deliverLiveFrame(1L, 1f, nowMs = 0L)
        zoom.setTarget(2f, nowMs = 10L)
        drawAndPresent(10L)
        assertTrue(deliverLiveFrame(2L, 1.6f, nowMs = 50L))

        zoom.clearFrames()
        assertFalse(zoom.hasFrame)
        assertEquals(1f, zoom.scale, 0f)
        zoom.onFrame(3L)
        assertFalse(zoom.hasMatch)
        zoom.onResult(3L, 1.6f)
        assertEquals(1.25f, zoom.scale, 0.0001f)
    }

    @Test
    fun largeJumpsStayBoundedAndSkippedFramesDoNotAccumulate() {
        zoom.setTarget(10f, 0L)
        for (i in 1L..500L) zoom.onResult(i, 1f)
        zoom.onFrame(1)
        assertFalse(zoom.hasMatch)
        zoom.onFrame(500)
        assertEquals(3f, zoom.scale, 0f)
        zoom.setTarget(Float.NaN, 10L)
        assertEquals(1f, zoom.scale, 0f)
    }
}
