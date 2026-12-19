package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Result of stepping [LiveVehicleTracker] with the latest frame's detections.
 */
data class TrackerStepResult(
    val activeTrackId: Long?,
    val smoothedBox: NormalizedBoundingBox?,
    val matchedDetection: LocalCropSelection?,
    val isLocked: Boolean,
    val isAcquiring: Boolean,
    val isOccluded: Boolean,
    val triggerPass1: Boolean,
    val captureNewAngleSample: Boolean,
    val requiresAppearanceVerification: Boolean = false,
    val isLensSettling: Boolean = false,
    val unlockedPreviousTrackId: Long?,
    val frameMotionDelta: Float = 0f
)

/**
 * Outcome of tapping a normalized `(0..1000)` point in the live camera viewfinder.
 */
sealed interface TapSelectResult {
    /** No tracked vehicle covers the tapped point -> perform standard tap-to-focus only. */
    data object NoVehicleAtPoint : TapSelectResult

    /** Tapped point hit the currently active track -> refocus without disrupting the active lock. */
    data class AlreadyActive(val trackId: Long) : TapSelectResult

    /** Tapped point hit a different tracked vehicle -> immediately switch lock onto [newTrackId]. */
    data class SwitchedTrack(
        val previousTrackId: Long?,
        val newTrackId: Long,
        val smoothedBox: NormalizedBoundingBox
    ) : TapSelectResult
}

/**
 * Shake-tolerant, class-agnostic Multi-Object Tracker (MOT) for live vehicle scanning.
 *
 * Key design properties:
 * - **1-to-1 Multi-Object Tracking:** Tracks every visible vehicle simultaneously (`Track #1, #2, ...`)
 *   using greedy best-pair spatial assignment so panning across parked or passing vehicles keeps
 *   distinct IDs and prevents Car B from hijacking Car A's active track or Pass-2 refinement.
 * - **Class-agnostic matching:** Ignores COCO class label flicker (`car` <-> `truck` <-> `bus`)
 *   and maintains continuity by spatial IoU, velocity-predicted centroid proximity, and scale.
 * - **On-demand appearance verification hook:** Flags [TrackerStepResult.requiresAppearanceVerification]
 *   whenever an active track re-attaches after an occlusion gap or large single-frame jump so the
 *   caller can verify visual identity with an on-device embedding model without per-frame overhead.
 * - **Solo-vehicle retention & shake protection:** Preserves lock during heavy hand shake and
 *   in-flight Pass 1 scans when only a single vehicle is present.
 */
class LiveVehicleTracker(
    private val acquireHoldMs: Long = ACQUIRE_HOLD_MS,
    private val occlusionGraceMs: Long = OCCLUSION_GRACE_MS,
    private val inFlightOcclusionGraceMs: Long = IN_FLIGHT_OCCLUSION_GRACE_MS,
    private val switchCooldownMs: Long = SWITCH_COOLDOWN_MS,
    private val cancelCooldownMs: Long = CANCEL_COOLDOWN_MS,
    private val lensSettleMs: Long = LENS_SETTLE_MS,
    private val challengerTakeoverMs: Long = CHALLENGER_TAKEOVER_MS
) {
    private var nextTrackId: Long = 1L
    private var cooldownUntilMs: Long = Long.MIN_VALUE
    private var isCancelCooldown: Boolean = false
    private var lensSettleUntilMs: Long = Long.MIN_VALUE
    private var pendingLensReattach: Boolean = false

    private val tracks = LinkedHashMap<Long, TrackedVehicle>()
    private var activeTrackId: Long? = null

    private data class TrackedVehicle(
        val id: Long,
        var rawBox: NormalizedBoundingBox,
        var smoothedBox: NormalizedBoundingBox,
        var lastSeenMs: Long,
        var velocityXPerMs: Float = 0f,
        var velocityYPerMs: Float = 0f,
        var centeredSinceMs: Long? = null,
        var centeredFrameCount: Int = 0,
        var pass1Triggered: Boolean = false,
        var lastAngleSampleMs: Long = 0L,
        var lastAngleAspectRatio: Float = 1f,
        var lastAngleArea: Float = 0f,
        var angleSamplesCaptured: Int = 0,
        var challengerSinceMs: Long? = null,
        var manualSelectUntilMs: Long = Long.MIN_VALUE
    )

    private data class MatchCandidate(
        val trackId: Long,
        val detectionIndex: Int,
        val score: Float
    )

    private data class MatchedTrackUpdate(
        val detection: LocalCropSelection,
        val gapMs: Long,
        val motionDelta: Float
    )

    fun reset() {
        tracks.clear()
        activeTrackId = null
        cooldownUntilMs = Long.MIN_VALUE
        isCancelCooldown = false
        lensSettleUntilMs = Long.MIN_VALUE
        pendingLensReattach = false
    }

    /**
     * Signals a physical lens switch or significant (`>= 30%`) pinch-zoom shift:
     * - Pauses new Pass-1 launches, angle sampling, and frame capture for [lensSettleMs] (~300 ms)
     *   while optics and autofocus settle.
     * - Preserves any already-locked track (never discarding a completed 1× result in case the
     *   new lens fails to focus), and arms scale-tolerant re-attachment + visual appearance
     *   verification on the first settled frame.
     * - If [resetUnfinishedPass1] is true (caller cancelled an in-flight 1× Pass 1 that hadn't
     *   produced a result yet), resets the active track's Pass-1 flag so a clean Pass 1 fires at
     *   the new lens once settled.
     */
    fun notifyLensOrZoomChanged(nowMs: Long, resetUnfinishedPass1: Boolean = false) {
        lensSettleUntilMs = nowMs + lensSettleMs
        val currentActiveId = activeTrackId
        val currentActive = currentActiveId?.let { tracks[it] }
        if (currentActive != null) {
            // Drop background tracks from the previous lens FOV so they cannot steal the active
            // vehicle after an optical zoom scale jump, while preserving the active track itself.
            tracks.entries.removeAll { it.key != currentActiveId }
            pendingLensReattach = true
            currentActive.challengerSinceMs = null
            if (resetUnfinishedPass1) {
                currentActive.pass1Triggered = false
                currentActive.angleSamplesCaptured = 0
            }
        } else {
            tracks.clear()
            pendingLensReattach = false
        }
    }

    /**
     * Cancels the current lock or in-progress acquisition with a brief [cancelCooldownMs] (~380 ms)
     * pause and no permanent blacklist, giving the user a quick beat to pan onto another vehicle.
     */
    fun cancelActiveLock(nowMs: Long): Long? {
        val previousId = activeTrackId
        if (previousId != null) {
            tracks.remove(previousId)
            activeTrackId = null
        }
        // Reset centering timers on all remaining tracks so acquisition restarts cleanly after cooldown
        for (track in tracks.values) {
            track.centeredSinceMs = null
            track.centeredFrameCount = 0
            track.challengerSinceMs = null
        }
        cooldownUntilMs = nowMs + cancelCooldownMs
        isCancelCooldown = true
        pendingLensReattach = false
        return previousId
    }

    /**
     * Smart tap-to-switch: checks whether `(normX, normY)` in upright `[0..1000]` coordinates hits
     * a currently tracked vehicle.
     * - Empty space -> [TapSelectResult.NoVehicleAtPoint] (naive tap-to-focus only)
     * - Already-locked vehicle -> [TapSelectResult.AlreadyActive] (refocus without dropping lock)
     * - Different tracked vehicle -> immediately promotes it to the active track with zero cooldown
     */
    fun selectTrackAtPoint(normX: Int, normY: Int, nowMs: Long): TapSelectResult {
        val hit = findTrackAtPoint(normX, normY, nowMs) ?: return TapSelectResult.NoVehicleAtPoint
        val currentActiveId = activeTrackId
        if (hit.id == currentActiveId) {
            return TapSelectResult.AlreadyActive(hit.id)
        }

        // Demote any previous active track cleanly back to a silent background track
        if (currentActiveId != null) {
            tracks[currentActiveId]?.let { prev ->
                prev.pass1Triggered = false
                prev.centeredSinceMs = null
                prev.centeredFrameCount = 0
                prev.challengerSinceMs = null
                prev.manualSelectUntilMs = Long.MIN_VALUE
            }
        }

        activeTrackId = hit.id
        cooldownUntilMs = Long.MIN_VALUE
        isCancelCooldown = false
        pendingLensReattach = false
        hit.pass1Triggered = false
        hit.angleSamplesCaptured = 0
        hit.challengerSinceMs = null
        hit.manualSelectUntilMs = nowMs + MANUAL_SELECT_GRACE_MS

        return TapSelectResult.SwitchedTrack(
            previousTrackId = currentActiveId,
            newTrackId = hit.id,
            smoothedBox = hit.smoothedBox
        )
    }

    /**
     * Rejects the currently active track after an on-demand visual appearance check determines
     * the matched vehicle is actually a different vehicle.
     *
     * Drops the old active track cleanly (returning its ID so the caller tears down its session
     * without overwriting Car A) and seeds a fresh background track at [replacementBox] with no
     * switch cooldown so the newly framed vehicle acquires smoothly.
     */
    fun rejectActiveTrackAsDifferentVehicle(
        replacementBox: NormalizedBoundingBox?,
        nowMs: Long
    ): Long? {
        val oldId = activeTrackId ?: return null
        tracks.remove(oldId)
        activeTrackId = null
        cooldownUntilMs = Long.MIN_VALUE
        isCancelCooldown = false
        pendingLensReattach = false

        if (replacementBox != null) {
            val newId = nextTrackId++
            val inAcquireZone = isInsideAcquireZone(replacementBox)
            tracks[newId] = TrackedVehicle(
                id = newId,
                rawBox = replacementBox,
                smoothedBox = replacementBox,
                lastSeenMs = nowMs,
                centeredSinceMs = if (inAcquireZone) nowMs else null,
                centeredFrameCount = if (inAcquireZone) 1 else 0
            )
        }
        return oldId
    }

    fun update(
        detections: List<LocalCropSelection>,
        nowMs: Long,
        isScanInFlight: Boolean = false
    ): TrackerStepResult {
        if (lensSettleUntilMs != Long.MIN_VALUE && nowMs < lensSettleUntilMs) {
            val active = activeTrackId?.let { tracks[it] }
            return if (active != null) {
                // Keep active lock & 1× result intact during optics/AF settle without spawning
                // mid-transition tracks or triggering Pass 1/Pass 2 on blurry frames.
                active.lastSeenMs = nowMs
                TrackerStepResult(
                    activeTrackId = active.id,
                    smoothedBox = active.smoothedBox,
                    matchedDetection = null,
                    isLocked = true,
                    isAcquiring = false,
                    isOccluded = false,
                    triggerPass1 = false,
                    captureNewAngleSample = false,
                    requiresAppearanceVerification = false,
                    isLensSettling = true,
                    unlockedPreviousTrackId = null
                )
            } else {
                TrackerStepResult(
                    activeTrackId = null,
                    smoothedBox = null,
                    matchedDetection = null,
                    isLocked = false,
                    isAcquiring = false,
                    isOccluded = false,
                    triggerPass1 = false,
                    captureNewAngleSample = false,
                    requiresAppearanceVerification = false,
                    isLensSettling = true,
                    unlockedPreviousTrackId = null
                )
            }
        }

        val matchedUpdates = associateDetectionsToTracks(detections, nowMs)

        val currentActiveId = activeTrackId
        if (currentActiveId != null) {
            val active = tracks[currentActiveId]
            if (active != null) {
                return stepActiveTrack(active, matchedUpdates, nowMs, isScanInFlight)
            }
            activeTrackId = null
        }

        return stepAcquiring(matchedUpdates, nowMs)
    }

    /**
     * Performs 1-to-1 greedy optimal matching between all live [tracks] and incoming [detections],
     * updates matched tracks, creates background tracks for newly seen vehicles, and prunes stale
     * non-active tracks.
     */
    private fun associateDetectionsToTracks(
        detections: List<LocalCropSelection>,
        nowMs: Long
    ): Map<Long, MatchedTrackUpdate> {
        val isSolo = tracks.size == 1 && detections.size == 1
        val candidates = ArrayList<MatchCandidate>()

        for (track in tracks.values) {
            val dtMs = (nowMs - track.lastSeenMs).coerceIn(1L, 500L)
            val predictedBox = predictBox(track, dtMs)
            val allowZoomScaleJump = pendingLensReattach &&
                nowMs >= lensSettleUntilMs &&
                track.id == activeTrackId
            for (detIdx in detections.indices) {
                val box = detections[detIdx].normalizedVehicleBox
                val matchesRef = isSpatiallyContinuous(track.rawBox, box, isSoloCandidate = isSolo)
                val matchesPred = isSpatiallyContinuous(predictedBox, box, isSoloCandidate = isSolo)
                val matchesZoomReattach = allowZoomScaleJump &&
                    centroidDistance(track.rawBox, box) <= LENS_REATTACH_CENTROID_DIST
                if (!matchesRef && !matchesPred && !matchesZoomReattach) continue

                val iou = max(computeIoU(track.rawBox, box), computeIoU(predictedBox, box))
                val dist = min(centroidDistance(track.rawBox, box), centroidDistance(predictedBox, box))
                val score = iou * 2.0f - dist
                candidates.add(MatchCandidate(track.id, detIdx, score))
            }
        }

        candidates.sortByDescending { it.score }

        val matchedUpdates = HashMap<Long, MatchedTrackUpdate>()
        val usedTracks = HashSet<Long>()
        val usedDetections = HashSet<Int>()

        for (pair in candidates) {
            if (pair.trackId in usedTracks || pair.detectionIndex in usedDetections) continue
            val track = tracks[pair.trackId] ?: continue
            val detection = detections[pair.detectionIndex]
            val box = detection.normalizedVehicleBox
            val gapMs = (nowMs - track.lastSeenMs).coerceAtLeast(0L)
            val dtMs = gapMs.coerceIn(1L, 500L)
            val motionDelta = centroidDistance(track.rawBox, box)

            updateVelocity(track, box, dtMs)
            track.rawBox = box
            track.smoothedBox = if (pendingLensReattach && pair.trackId == activeTrackId) {
                box
            } else {
                adaptiveSmoothBox(track.smoothedBox, box)
            }
            track.lastSeenMs = nowMs
            updateCenteringState(track, box, nowMs)

            usedTracks.add(pair.trackId)
            usedDetections.add(pair.detectionIndex)
            matchedUpdates[pair.trackId] = MatchedTrackUpdate(
                detection = detection,
                gapMs = gapMs,
                motionDelta = motionDelta
            )
        }

        // Spawn fresh background tracks for detections not claimed by any existing track
        for (detIdx in detections.indices) {
            if (detIdx in usedDetections) continue
            val detection = detections[detIdx]
            val box = detection.normalizedVehicleBox
            val newId = nextTrackId++
            val inAcquire = isInsideAcquireZone(box)
            val newTrack = TrackedVehicle(
                id = newId,
                rawBox = box,
                smoothedBox = box,
                lastSeenMs = nowMs,
                centeredSinceMs = if (inAcquire) nowMs else null,
                centeredFrameCount = if (inAcquire) 1 else 0
            )
            tracks[newId] = newTrack
            matchedUpdates[newId] = MatchedTrackUpdate(
                detection = detection,
                gapMs = 0L,
                motionDelta = 0f
            )
        }

        // Prune expired background tracks; decay velocity on briefly missed background tracks
        val iterator = tracks.entries.iterator()
        while (iterator.hasNext()) {
            val (id, track) = iterator.next()
            if (id == activeTrackId) continue
            if (id !in matchedUpdates) {
                if (nowMs - track.lastSeenMs > BACKGROUND_TRACK_TTL_MS) {
                    iterator.remove()
                } else {
                    track.velocityXPerMs *= 0.8f
                    track.velocityYPerMs *= 0.8f
                }
            }
        }

        return matchedUpdates
    }

    private fun updateCenteringState(
        track: TrackedVehicle,
        box: NormalizedBoundingBox,
        nowMs: Long
    ) {
        if (isInsideAcquireZone(box)) {
            if (track.centeredSinceMs == null) {
                track.centeredSinceMs = nowMs
                track.centeredFrameCount = 1
            } else {
                track.centeredFrameCount += 1
            }
        } else {
            track.centeredSinceMs = null
            track.centeredFrameCount = 0
        }
    }

    private fun stepActiveTrack(
        track: TrackedVehicle,
        matchedUpdates: Map<Long, MatchedTrackUpdate>,
        nowMs: Long,
        isScanInFlight: Boolean
    ): TrackerStepResult {
        val update = matchedUpdates[track.id]

        if (update != null) {
            val matched = update.detection
            val box = matched.normalizedVehicleBox
            val postLensReattach = pendingLensReattach
            if (pendingLensReattach) {
                pendingLensReattach = false
            }

            // Only switch targets if a *different* tracked vehicle holds the center while the locked
            // vehicle has drifted off-center (and never interrupt an in-flight Pass 1 scan or an
            // explicitly tapped off-center vehicle during its manual-select grace window).
            val lockedInCenter = isInsideLockRetentionZone(box)
            val inManualGrace = nowMs < track.manualSelectUntilMs
            if (!lockedInCenter && !isScanInFlight && !inManualGrace) {
                val hasChallenger = findBestCenteredOtherTrack(track.id, matchedUpdates) != null
                if (hasChallenger) {
                    val since = track.challengerSinceMs ?: nowMs.also { track.challengerSinceMs = it }
                    if (nowMs - since >= challengerTakeoverMs) {
                        return unlockActiveTrack(track.id, nowMs, matchedUpdates)
                    }
                } else {
                    track.challengerSinceMs = null
                }
            } else {
                track.challengerSinceMs = null
            }

            var triggerPass1 = false
            var captureAngle = false

            if (!track.pass1Triggered) {
                track.pass1Triggered = true
                triggerPass1 = true
                recordAngleAnchor(track, box, nowMs)
            } else if (track.angleSamplesCaptured < MAX_ANGLE_SAMPLES && isReasonableAngleFrame(box)) {
                val elapsedSinceLast = nowMs - track.lastAngleSampleMs
                val aspect = boxAspectRatio(box)
                val area = boxAreaFraction(box)
                val aspectShift = abs(aspect - track.lastAngleAspectRatio) / max(0.1f, track.lastAngleAspectRatio)
                val areaShift = abs(area - track.lastAngleArea) / max(0.01f, track.lastAngleArea)

                val meaningfulAngleChange =
                    (postLensReattach && areaShift >= AREA_SHIFT_THRESHOLD) ||
                        (elapsedSinceLast >= MIN_ANGLE_INTERVAL_MS && (aspectShift >= ASPECT_SHIFT_THRESHOLD || areaShift >= AREA_SHIFT_THRESHOLD)) ||
                        elapsedSinceLast >= FALLBACK_PAN_ANGLE_INTERVAL_MS

                if (meaningfulAngleChange) {
                    captureAngle = true
                    recordAngleAnchor(track, box, nowMs)
                }
            }

            val needsAppearanceCheck = track.pass1Triggered && !triggerPass1 && (
                postLensReattach ||
                    update.gapMs >= APPEARANCE_VERIFY_GAP_MS ||
                    update.motionDelta >= LARGE_JUMP_VERIFY_DIST
                )

            return TrackerStepResult(
                activeTrackId = track.id,
                smoothedBox = track.smoothedBox,
                matchedDetection = matched,
                isLocked = true,
                isAcquiring = false,
                isOccluded = false,
                triggerPass1 = triggerPass1,
                captureNewAngleSample = captureAngle,
                requiresAppearanceVerification = needsAppearanceCheck,
                isLensSettling = false,
                unlockedPreviousTrackId = null,
                frameMotionDelta = update.motionDelta
            )
        }

        // Active track was not matched this frame (occluded, shook off-screen, or user panned away).
        // If another vehicle is steadily holding the center crosshair (and Pass 1 isn't in flight),
        // let it take over cleanly instead of stalling for the full occlusion grace window.
        if (!isScanInFlight) {
            val hasChallenger = findBestCenteredOtherTrack(track.id, matchedUpdates) != null
            if (hasChallenger) {
                val since = track.challengerSinceMs ?: nowMs.also { track.challengerSinceMs = it }
                if (nowMs - since >= challengerTakeoverMs) {
                    return unlockActiveTrack(track.id, nowMs, matchedUpdates)
                }
            } else {
                track.challengerSinceMs = null
            }
        }

        val effectiveGraceMs = if (isScanInFlight) inFlightOcclusionGraceMs else occlusionGraceMs
        val missingForMs = nowMs - track.lastSeenMs
        if (missingForMs <= effectiveGraceMs) {
            track.velocityXPerMs *= 0.8f
            track.velocityYPerMs *= 0.8f
            return TrackerStepResult(
                activeTrackId = track.id,
                smoothedBox = track.smoothedBox,
                matchedDetection = null,
                isLocked = true,
                isAcquiring = false,
                isOccluded = true,
                triggerPass1 = false,
                captureNewAngleSample = false,
                requiresAppearanceVerification = false,
                unlockedPreviousTrackId = null
            )
        }

        return unlockActiveTrack(track.id, nowMs, matchedUpdates)
    }

    private fun unlockActiveTrack(
        previousId: Long,
        nowMs: Long,
        matchedUpdates: Map<Long, MatchedTrackUpdate>
    ): TrackerStepResult {
        tracks.remove(previousId)
        activeTrackId = null
        cooldownUntilMs = nowMs + switchCooldownMs
        isCancelCooldown = false

        val nextCandidate = findBestCenteredTrack(matchedUpdates)
        val nextDetection = nextCandidate?.let { matchedUpdates[it.id]?.detection }

        return TrackerStepResult(
            activeTrackId = null,
            smoothedBox = nextCandidate?.smoothedBox,
            matchedDetection = nextDetection,
            isLocked = false,
            isAcquiring = nextCandidate != null,
            isOccluded = false,
            triggerPass1 = false,
            captureNewAngleSample = false,
            requiresAppearanceVerification = false,
            unlockedPreviousTrackId = previousId
        )
    }

    private fun stepAcquiring(
        matchedUpdates: Map<Long, MatchedTrackUpdate>,
        nowMs: Long
    ): TrackerStepResult {
        if (isCancelCooldown) {
            if (nowMs < cooldownUntilMs) {
                for (track in tracks.values) {
                    track.centeredSinceMs = null
                    track.centeredFrameCount = 0
                }
                return TrackerStepResult(
                    activeTrackId = null,
                    smoothedBox = null,
                    matchedDetection = null,
                    isLocked = false,
                    isAcquiring = false,
                    isOccluded = false,
                    triggerPass1 = false,
                    captureNewAngleSample = false,
                    requiresAppearanceVerification = false,
                    unlockedPreviousTrackId = null
                )
            }
            isCancelCooldown = false
        }

        val candidate = findBestCenteredTrack(matchedUpdates)
        if (candidate == null) {
            val coasting = tracks.values
                .filter { it.centeredSinceMs != null && (nowMs - it.lastSeenMs) <= BACKGROUND_TRACK_TTL_MS }
                .minByOrNull { distanceToCrosshair(it.rawBox) }
            return TrackerStepResult(
                activeTrackId = null,
                smoothedBox = coasting?.smoothedBox,
                matchedDetection = null,
                isLocked = false,
                isAcquiring = coasting != null,
                isOccluded = false,
                triggerPass1 = false,
                captureNewAngleSample = false,
                requiresAppearanceVerification = false,
                unlockedPreviousTrackId = null
            )
        }

        val centeredSince = candidate.centeredSinceMs ?: nowMs.also {
            candidate.centeredSinceMs = it
            candidate.centeredFrameCount = max(1, candidate.centeredFrameCount)
        }
        val heldLongEnough = (nowMs - centeredSince) >= acquireHoldMs && candidate.centeredFrameCount >= 2
        val cooldownElapsed = cooldownUntilMs == Long.MIN_VALUE || nowMs >= cooldownUntilMs
        val detection = matchedUpdates[candidate.id]?.detection

        if (heldLongEnough && cooldownElapsed) {
            activeTrackId = candidate.id
            candidate.pass1Triggered = true
            candidate.challengerSinceMs = null
            recordAngleAnchor(candidate, candidate.rawBox, nowMs)

            return TrackerStepResult(
                activeTrackId = candidate.id,
                smoothedBox = candidate.smoothedBox,
                matchedDetection = detection,
                isLocked = true,
                isAcquiring = false,
                isOccluded = false,
                triggerPass1 = true,
                captureNewAngleSample = false,
                requiresAppearanceVerification = false,
                unlockedPreviousTrackId = null
            )
        }

        return TrackerStepResult(
            activeTrackId = null,
            smoothedBox = candidate.smoothedBox,
            matchedDetection = detection,
            isLocked = false,
            isAcquiring = true,
            isOccluded = false,
            triggerPass1 = false,
            captureNewAngleSample = false,
            requiresAppearanceVerification = false,
            unlockedPreviousTrackId = null
        )
    }

    private fun findTrackAtPoint(
        normX: Int,
        normY: Int,
        nowMs: Long
    ): TrackedVehicle? {
        val liveTracks = tracks.values.filter {
            it.id == activeTrackId || (nowMs - it.lastSeenMs) <= BACKGROUND_TRACK_TTL_MS
        }
        if (liveTracks.isEmpty()) return null

        fun pointDist(box: NormalizedBoundingBox): Float {
            val cx = (box.xmin + box.xmax) / 2f
            val cy = (box.ymin + box.ymax) / 2f
            return hypot((normX - cx).toDouble(), (normY - cy).toDouble()).toFloat()
        }

        // Prefer exact box hit first; fall back to slightly padded hit for compact distant cars
        val exactHits = liveTracks.filter { track ->
            val b = track.smoothedBox
            normX in b.xmin..b.xmax && normY in b.ymin..b.ymax
        }
        if (exactHits.isNotEmpty()) {
            return exactHits.minByOrNull { pointDist(it.smoothedBox) }
        }

        val paddedHits = liveTracks.filter { track ->
            val b = track.smoothedBox
            normX in (b.xmin - TAP_HIT_MARGIN)..(b.xmax + TAP_HIT_MARGIN) &&
                normY in (b.ymin - TAP_HIT_MARGIN)..(b.ymax + TAP_HIT_MARGIN)
        }
        return paddedHits.minByOrNull { pointDist(it.smoothedBox) }
    }

    private fun findBestCenteredTrack(
        matchedUpdates: Map<Long, MatchedTrackUpdate>
    ): TrackedVehicle? = tracks.values
        .filter { it.id in matchedUpdates && isInsideAcquireZone(it.rawBox) }
        .minByOrNull { distanceToCrosshair(it.rawBox) }

    private fun findBestCenteredOtherTrack(
        excludeTrackId: Long,
        matchedUpdates: Map<Long, MatchedTrackUpdate>
    ): TrackedVehicle? = tracks.values
        .filter { it.id != excludeTrackId && it.id in matchedUpdates && isInsideAcquireZone(it.rawBox) }
        .minByOrNull { distanceToCrosshair(it.rawBox) }

    private fun recordAngleAnchor(track: TrackedVehicle, box: NormalizedBoundingBox, nowMs: Long) {
        track.lastAngleSampleMs = nowMs
        track.lastAngleAspectRatio = boxAspectRatio(box)
        track.lastAngleArea = boxAreaFraction(box)
        track.angleSamplesCaptured += 1
    }

    private fun updateVelocity(track: TrackedVehicle, newBox: NormalizedBoundingBox, dtMs: Long) {
        val oldCx = (track.rawBox.xmin + track.rawBox.xmax) / 2f
        val oldCy = (track.rawBox.ymin + track.rawBox.ymax) / 2f
        val newCx = (newBox.xmin + newBox.xmax) / 2f
        val newCy = (newBox.ymin + newBox.ymax) / 2f
        val instVx = ((newCx - oldCx) / dtMs).coerceIn(-1.5f, 1.5f)
        val instVy = ((newCy - oldCy) / dtMs).coerceIn(-1.5f, 1.5f)
        track.velocityXPerMs = track.velocityXPerMs * 0.55f + instVx * 0.45f
        track.velocityYPerMs = track.velocityYPerMs * 0.55f + instVy * 0.45f
    }

    private fun predictBox(track: TrackedVehicle, dtMs: Long): NormalizedBoundingBox {
        val clampedDt = dtMs.coerceAtMost(220L)
        val dx = (track.velocityXPerMs * clampedDt).roundToInt()
        val dy = (track.velocityYPerMs * clampedDt).roundToInt()
        val w = (track.rawBox.xmax - track.rawBox.xmin).coerceAtLeast(1)
        val h = (track.rawBox.ymax - track.rawBox.ymin).coerceAtLeast(1)
        val newXmin = (track.rawBox.xmin + dx).coerceIn(0, 1000 - w)
        val newYmin = (track.rawBox.ymin + dy).coerceIn(0, 1000 - h)
        return NormalizedBoundingBox(
            ymin = newYmin,
            xmin = newXmin,
            ymax = (newYmin + h).coerceIn(0, 1000),
            xmax = (newXmin + w).coerceIn(0, 1000)
        )
    }

    internal fun isSpatiallyContinuous(
        a: NormalizedBoundingBox,
        b: NormalizedBoundingBox,
        isSoloCandidate: Boolean = false
    ): Boolean {
        val iou = computeIoU(a, b)
        if (iou >= MIN_CONTINUITY_IOU) return true

        val dist = centroidDistance(a, b)
        val areaA = boxAreaFraction(a)
        val areaB = boxAreaFraction(b)
        val areaRatio = min(areaA, areaB) / max(0.0001f, max(areaA, areaB))

        if (dist <= MAX_CONTINUITY_CENTROID_DIST && areaRatio >= MIN_CONTINUITY_AREA_RATIO) {
            return true
        }
        // When only a single vehicle is visible in frame, tolerate heavy camera shake without dropping lock
        return isSoloCandidate &&
            dist <= SOLO_SHAKE_CENTROID_DIST &&
            areaRatio >= SOLO_SHAKE_AREA_RATIO
    }

    /**
     * Velocity-adaptive EMA filter: damps hand jitter when steady, tracks fast pans responsively.
     */
    private fun adaptiveSmoothBox(
        prev: NormalizedBoundingBox,
        next: NormalizedBoundingBox
    ): NormalizedBoundingBox {
        val delta = centroidDistance(prev, next)
        val t = ((delta - 0.015f) / 0.14f).coerceIn(0f, 1f)
        val alpha = MIN_EMA_ALPHA + t * (MAX_EMA_ALPHA - MIN_EMA_ALPHA)
        val inv = 1f - alpha
        return NormalizedBoundingBox(
            ymin = (prev.ymin * inv + next.ymin * alpha).roundToInt().coerceIn(0, 1000),
            xmin = (prev.xmin * inv + next.xmin * alpha).roundToInt().coerceIn(0, 1000),
            ymax = (prev.ymax * inv + next.ymax * alpha).roundToInt().coerceIn(0, 1000),
            xmax = (prev.xmax * inv + next.xmax * alpha).roundToInt().coerceIn(0, 1000)
        )
    }

    private fun isInsideAcquireZone(box: NormalizedBoundingBox): Boolean =
        containsCrosshair(box) || distanceToCrosshair(box) <= ACQUIRE_CENTER_DIST

    private fun isInsideLockRetentionZone(box: NormalizedBoundingBox): Boolean =
        containsCrosshair(box) || distanceToCrosshair(box) <= RETAIN_CENTER_DIST

    private fun isReasonableAngleFrame(box: NormalizedBoundingBox): Boolean {
        val clipped = box.xmin <= 15 || box.xmax >= 985 || box.ymin <= 15 || box.ymax >= 985
        return !clipped && boxAreaFraction(box) >= 0.025f
    }

    private fun containsCrosshair(box: NormalizedBoundingBox): Boolean =
        CROSSHAIR_X in box.xmin..box.xmax && CROSSHAIR_Y in box.ymin..box.ymax

    private fun distanceToCrosshair(box: NormalizedBoundingBox): Float {
        val cx = (box.xmin + box.xmax) / 2000f
        val cy = (box.ymin + box.ymax) / 2000f
        return hypot((cx - 0.50f).toDouble(), (cy - 0.47f).toDouble()).toFloat()
    }

    private fun centroidDistance(a: NormalizedBoundingBox, b: NormalizedBoundingBox): Float {
        val ax = (a.xmin + a.xmax) / 2000f
        val ay = (a.ymin + a.ymax) / 2000f
        val bx = (b.xmin + b.xmax) / 2000f
        val by = (b.ymin + b.ymax) / 2000f
        return hypot((ax - bx).toDouble(), (ay - by).toDouble()).toFloat()
    }

    private fun boxAspectRatio(box: NormalizedBoundingBox): Float {
        val w = max(1, box.xmax - box.xmin).toFloat()
        val h = max(1, box.ymax - box.ymin).toFloat()
        return w / h
    }

    private fun boxAreaFraction(box: NormalizedBoundingBox): Float {
        val w = max(0, box.xmax - box.xmin) / 1000f
        val h = max(0, box.ymax - box.ymin) / 1000f
        return w * h
    }

    companion object {
        const val ACQUIRE_HOLD_MS: Long = 260L
        const val OCCLUSION_GRACE_MS: Long = 1_200L
        const val IN_FLIGHT_OCCLUSION_GRACE_MS: Long = 2_000L
        const val SWITCH_COOLDOWN_MS: Long = 1_500L
        const val CANCEL_COOLDOWN_MS: Long = 380L
        const val LENS_SETTLE_MS: Long = 300L
        const val CHALLENGER_TAKEOVER_MS: Long = 650L
        const val MANUAL_SELECT_GRACE_MS: Long = 2_500L
        const val MAX_ANGLE_SAMPLES: Int = 3
        const val APPEARANCE_VERIFY_GAP_MS: Long = 150L
        const val LARGE_JUMP_VERIFY_DIST: Float = 0.24f

        private const val LENS_REATTACH_CENTROID_DIST: Float = 0.35f
        private const val TAP_HIT_MARGIN: Int = 30
        private const val BACKGROUND_TRACK_TTL_MS: Long = 450L
        private const val MIN_ANGLE_INTERVAL_MS: Long = 900L
        private const val FALLBACK_PAN_ANGLE_INTERVAL_MS: Long = 1_800L
        private const val ASPECT_SHIFT_THRESHOLD: Float = 0.16f
        private const val AREA_SHIFT_THRESHOLD: Float = 0.22f

        private const val CROSSHAIR_X: Int = 500
        private const val CROSSHAIR_Y: Int = 470
        private const val ACQUIRE_CENTER_DIST: Float = 0.28f
        private const val RETAIN_CENTER_DIST: Float = 0.34f

        private const val MIN_CONTINUITY_IOU: Float = 0.12f
        private const val MAX_CONTINUITY_CENTROID_DIST: Float = 0.34f
        private const val MIN_CONTINUITY_AREA_RATIO: Float = 0.28f
        private const val SOLO_SHAKE_CENTROID_DIST: Float = 0.55f
        private const val SOLO_SHAKE_AREA_RATIO: Float = 0.20f

        private const val MIN_EMA_ALPHA: Float = 0.28f
        private const val MAX_EMA_ALPHA: Float = 0.68f

        fun computeIoU(a: NormalizedBoundingBox, b: NormalizedBoundingBox): Float {
            val interLeft = max(a.xmin, b.xmin)
            val interTop = max(a.ymin, b.ymin)
            val interRight = min(a.xmax, b.xmax)
            val interBottom = min(a.ymax, b.ymax)
            val interW = max(0, interRight - interLeft)
            val interH = max(0, interBottom - interTop)
            val interArea = interW.toLong() * interH.toLong()
            if (interArea <= 0L) return 0f

            val areaA = max(0, a.xmax - a.xmin).toLong() * max(0, a.ymax - a.ymin).toLong()
            val areaB = max(0, b.xmax - b.xmin).toLong() * max(0, b.ymax - b.ymin).toLong()
            val union = areaA + areaB - interArea
            if (union <= 0L) return 0f
            return interArea.toFloat() / union.toFloat()
        }
    }
}
