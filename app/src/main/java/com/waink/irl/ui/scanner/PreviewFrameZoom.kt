package com.waink.irl.ui.scanner

/**
 * Render instruction computed by [PreviewFrameZoom] for the current GL preview state.
 */
internal sealed interface PreviewDrawPlan {
    /** Nothing changed since the last swap. */
    data object Skip : PreviewDrawPlan

    /** Defer presentation until [retryAtMs] while waiting for metadata or draining overshoot frames. */
    data class Defer(val retryAtMs: Long) : PreviewDrawPlan

    /** Draw the current live camera `SurfaceTexture` with temporary crop [scale]. */
    data class DrawLive(val scale: Float) : PreviewDrawPlan

    /**
     * Draw the GPU-preserved wide snapshot texture with crop [scale] so rapid pinch-in-and-out
     * reversals can smoothly uncrop to wide without freezing or rebounding onto stale zoomed frames.
     */
    data class DrawSnapshot(val scale: Float, val holdDeadlineMs: Long) : PreviewDrawPlan
}

/**
 * One instance per camera binding. Pairs each `SurfaceTexture` frame with the Camera2 capture
 * result carrying the same sensor timestamp, and prevents pinch-in-and-out zoom rebounds:
 *
 * 1. When zoom-in requests are in flight above the current live frame, signals the renderer to
 *    preserve a GPU snapshot of that wide frame before a tighter camera frame overwrites it.
 * 2. If the user reverses out while tighter frames are still draining from Camera2, renders
 *    smoothly from the preserved wide snapshot (or holds the last swap if no snapshot is fresh)
 *    until a compatible live frame (`applied <= desired`) exits the ISP.
 *
 * All access is serialized on the preview GL thread.
 */
internal class PreviewFrameZoom {
    private val results = LinkedHashMap<Long, Float>()
    private var frameTimestamp: Long? = null
    private var frameZoom: Float? = null
    private var target: Float? = null
    private var peakTargetOnFrame: Float? = null

    private var snapshotZoom: Float? = null
    private var snapshotCapturedAtMs: Long = 0L

    private var presented: Boolean = false
    private var presentedSnapshot: Boolean = false
    private var lastScale: Float = 1f
    private var visibleZoom: Float? = null
    private var holdStartedAtMs: Long? = null
    private var metadataWaitStartedAtMs: Long? = null

    val hasFrame get() = frameTimestamp != null
    val hasMatch get() = frameZoom != null

    val scale: Float
        get() = computeScale(frameZoom, target)

    fun setTarget(ratio: Float, nowMs: Long = 0L) {
        val clean = ratio.takeIf { it.isFinite() && it > 0f }
        target = clean
        if (clean != null) {
            val prevPeak = peakTargetOnFrame
            if (prevPeak == null || clean > prevPeak) {
                peakTargetOnFrame = clean
            }
            // If user starts zooming back in above a held snapshot and live already matches,
            // planDraw will seamlessly exit snapshot on the very next draw().
            val snap = snapshotZoom
            if (snap != null && nowMs - snapshotCapturedAtMs > SNAPSHOT_MAX_AGE_MS) {
                snapshotZoom = null
            }
        }
    }

    /**
     * Called right BEFORE `SurfaceTexture.updateTexImage()` overwrites the live texture.
     * Returns `true` when the outgoing live frame is wider than pending zoom-in targets and
     * at least as wide as any existing fresh snapshot, so preserving it on the GPU allows
     * instant rebound-free zoom-out if the user reverses while tighter frames are in flight.
     */
    fun shouldCaptureSnapshotBeforeFrame(nowMs: Long): Boolean {
        val liveZoom = frameZoom ?: return false
        val peak = peakTargetOnFrame ?: target ?: return false
        if (peak <= liveZoom * ZOOM_TOLERANCE) return false

        val existingSnap = snapshotZoom
        val snapFresh = existingSnap != null && (nowMs - snapshotCapturedAtMs) <= SNAPSHOT_MAX_AGE_MS
        return !snapFresh || liveZoom <= existingSnap!! * ZOOM_TOLERANCE
    }

    fun onSnapshotCaptured(nowMs: Long) {
        val liveZoom = frameZoom ?: return
        snapshotZoom = liveZoom
        snapshotCapturedAtMs = nowMs
    }

    fun onFrame(timestamp: Long) {
        frameTimestamp = timestamp
        frameZoom = results.remove(timestamp)
        peakTargetOnFrame = target
        presented = false
        metadataWaitStartedAtMs = null
    }

    /** Returns true when metadata arrives after its image is already in the texture. */
    fun onResult(timestamp: Long, ratio: Float): Boolean {
        if (timestamp <= 0L || !ratio.isFinite() || ratio <= 0f) return false
        if (timestamp == frameTimestamp) {
            frameZoom = ratio
            if (presented && !presentedSnapshot) {
                visibleZoom = ratio * lastScale
            }
            return true
        }
        // Capture results also arrive for skipped frames and still captures.
        results[timestamp] = ratio
        if (results.size > 24) results.remove(results.keys.first())
        return false
    }

    /**
     * Computes the exact draw action for the current GL thread tick at [nowMs].
     */
    fun planDraw(nowMs: Long): PreviewDrawPlan {
        if (!hasFrame) return PreviewDrawPlan.Skip

        val desired = target
        val applied = frameZoom
        val visible = visibleZoom

        // Expire old snapshots so a slow pinch-out seconds later never flashes a stale scene
        val freshSnap = snapshotZoom?.takeIf { (nowMs - snapshotCapturedAtMs) <= SNAPSHOT_MAX_AGE_MS }
        if (freshSnap == null) {
            snapshotZoom = null
        }

        // 1. Check whether the incoming live frame is an overshoot (tighter than what the user wants
        //    or is already seeing) while Camera2 is still draining older zoom-in requests.
        if (desired != null) {
            val snapCanServe = freshSnap != null && freshSnap <= desired * ZOOM_TOLERANCE
            val liveOvershootsTarget = applied != null && applied > desired * ZOOM_TOLERANCE
            val liveOvershootsVisible = applied != null && visible != null &&
                applied > maxOf(visible, desired) * ZOOM_TOLERANCE

            val inOvershootHold = when {
                // If we have a fresh wide snapshot and live is tighter than desired, draw smoothly
                // from the snapshot instead of rebounding or sticking at a tighter intermediate zoom.
                snapCanServe && (liveOvershootsTarget || (applied == null && holdStartedAtMs != null)) -> true
                // Even without a snapshot, never rebound to a frame tighter than max(visible, desired).
                liveOvershootsVisible -> true
                // If already holding against overshoot and an unmatched frame arrives, keep holding
                // briefly rather than flashing an unknown-zoom frame.
                applied == null && holdStartedAtMs != null -> true
                else -> false
            }

            if (inOvershootHold) {
                val holdStart = holdStartedAtMs ?: nowMs.also { holdStartedAtMs = it }
                val holdDeadline = holdStart + MAX_HOLD_MS
                if (nowMs < holdDeadline) {
                    if (snapCanServe) {
                        val snapScale = computeScale(freshSnap, desired)
                        return if (!presented || !presentedSnapshot || snapScale != lastScale) {
                            PreviewDrawPlan.DrawSnapshot(snapScale, holdDeadline)
                        } else {
                            PreviewDrawPlan.Defer(holdDeadline)
                        }
                    }
                    return PreviewDrawPlan.Defer(holdDeadline)
                }
                // Failsafe: hold budget exhausted -> drop snapshot and resume live stream
                holdStartedAtMs = null
                snapshotZoom = null
            } else if (applied != null) {
                // Live frame is compatible (<= desired or monotonic zoom-out) -> exit hold cleanly
                holdStartedAtMs = null
                if (freshSnap != null && applied <= freshSnap * ZOOM_TOLERANCE &&
                    (peakTargetOnFrame ?: desired) <= applied * ZOOM_TOLERANCE
                ) {
                    snapshotZoom = null
                }
            }
        }

        // 2. If live metadata hasn't arrived yet while a temporary crop is active, give it a brief
        //    window to arrive before drawing unscaled.
        if (applied == null && lastScale > 1f) {
            val waitStart = metadataWaitStartedAtMs ?: nowMs.also { metadataWaitStartedAtMs = it }
            val waitDeadline = waitStart + METADATA_WAIT_MS
            if (nowMs < waitDeadline) {
                return PreviewDrawPlan.Defer(waitDeadline)
            }
        }

        val liveScale = computeScale(applied, desired)
        if (presented && !presentedSnapshot && liveScale == lastScale) {
            return PreviewDrawPlan.Skip
        }
        return PreviewDrawPlan.DrawLive(liveScale)
    }

    /** Only a successful buffer swap changes what the user sees. */
    fun onPresented(plan: PreviewDrawPlan) {
        when (plan) {
            is PreviewDrawPlan.DrawLive -> {
                lastScale = plan.scale
                presentedSnapshot = false
                visibleZoom = frameZoom?.times(plan.scale)
                presented = true
                metadataWaitStartedAtMs = null
            }
            is PreviewDrawPlan.DrawSnapshot -> {
                lastScale = plan.scale
                presentedSnapshot = true
                visibleZoom = snapshotZoom?.times(plan.scale)
                presented = true
                metadataWaitStartedAtMs = null
            }
            PreviewDrawPlan.Skip,
            is PreviewDrawPlan.Defer -> Unit
        }
    }

    fun clearPresentation() {
        presented = false
        presentedSnapshot = false
        lastScale = 1f
        visibleZoom = null
        snapshotZoom = null
        holdStartedAtMs = null
        metadataWaitStartedAtMs = null
    }

    fun clearFrames() {
        clearPresentation()
        frameTimestamp = null
        frameZoom = null
        peakTargetOnFrame = null
        results.clear()
    }

    private fun computeScale(appliedZoom: Float?, desiredZoom: Float?): Float {
        val applied = appliedZoom ?: return 1f
        val desired = desiredZoom ?: return 1f
        // A crop can be backed out immediately, but the camera must supply wider pixels.
        return (desired / applied).coerceIn(1f, 3f)
    }

    internal companion object {
        const val METADATA_WAIT_MS = 12L
        // Long enough to drain a 4-8 frame Camera2 / logical multi-camera pipeline on reversal
        // while still guaranteeing the preview can never freeze indefinitely.
        const val MAX_HOLD_MS = 750L
        const val SNAPSHOT_MAX_AGE_MS = 850L
        // Allow ~0.5% rounding when a camera implements zoom via integer sensor crop regions.
        const val ZOOM_TOLERANCE = 1.005f
    }
}
