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
    val unlockedPreviousTrackId: Long?,
    val frameMotionDelta: Float = 0f
)

/**
 * Shake-tolerant, class-agnostic spatial continuity tracker for live vehicle scanning.
 *
 * Key design properties:
 * - **Class-agnostic matching:** Ignores COCO class label flicker (`car` <-> `truck` <-> `bus`)
 *   and maintains continuity by spatial IoU, velocity-predicted centroid proximity, and scale.
 * - **Solo-vehicle retention:** Never drops a tracked vehicle merely for drifting off-center
 *   when it is the only vehicle in the frame; only hands off when the vehicle actually exits
 *   the frame past the grace window or another vehicle holds the center crosshair.
 * - **Shake & in-flight scan protection:** Uses an extended occlusion grace window while Pass 1
 *   recognition is in flight so fast camera shake or transient blur won't abort an active scan.
 * - **Velocity-adaptive smoothing:** Strongly damps micro hand tremor when still, while tracking
 *   fast panning and moving vehicles responsively.
 */
class LiveVehicleTracker(
    private val acquireHoldMs: Long = ACQUIRE_HOLD_MS,
    private val occlusionGraceMs: Long = OCCLUSION_GRACE_MS,
    private val inFlightOcclusionGraceMs: Long = IN_FLIGHT_OCCLUSION_GRACE_MS,
    private val switchCooldownMs: Long = SWITCH_COOLDOWN_MS,
    private val challengerTakeoverMs: Long = CHALLENGER_TAKEOVER_MS
) {
    private var nextTrackId: Long = 1L
    private var lastUnlockMs: Long = Long.MIN_VALUE

    private var activeTrack: ActiveTrack? = null
    private var acquiringCandidate: AcquiringCandidate? = null

    private data class ActiveTrack(
        val id: Long,
        var rawBox: NormalizedBoundingBox,
        var smoothedBox: NormalizedBoundingBox,
        var lastSeenMs: Long,
        var velocityXPerMs: Float = 0f,
        var velocityYPerMs: Float = 0f,
        var pass1Triggered: Boolean = false,
        var lastAngleSampleMs: Long = 0L,
        var lastAngleAspectRatio: Float = 1f,
        var lastAngleArea: Float = 0f,
        var angleSamplesCaptured: Int = 0,
        var challengerSinceMs: Long? = null
    )

    private data class AcquiringCandidate(
        var box: NormalizedBoundingBox,
        val firstSeenMs: Long,
        var lastSeenMs: Long,
        var frameCount: Int
    )

    fun reset() {
        activeTrack = null
        acquiringCandidate = null
        lastUnlockMs = Long.MIN_VALUE
    }

    fun update(
        detections: List<LocalCropSelection>,
        nowMs: Long,
        isScanInFlight: Boolean = false
    ): TrackerStepResult {
        val currentTrack = activeTrack
        if (currentTrack != null) {
            return updateActiveTrack(currentTrack, detections, nowMs, isScanInFlight)
        }
        return updateAcquiring(detections, nowMs)
    }

    private fun updateActiveTrack(
        track: ActiveTrack,
        detections: List<LocalCropSelection>,
        nowMs: Long,
        isScanInFlight: Boolean
    ): TrackerStepResult {
        val dtMs = (nowMs - track.lastSeenMs).coerceIn(1L, 500L)
        val predictedBox = predictBox(track, dtMs)
        val matched = findBestSpatialMatch(track.rawBox, predictedBox, detections)

        if (matched != null) {
            val box = matched.normalizedVehicleBox
            val motionDelta = centroidDistance(track.rawBox, box)
            updateVelocity(track, box, dtMs)
            track.rawBox = box
            track.smoothedBox = adaptiveSmoothBox(track.smoothedBox, box)
            track.lastSeenMs = nowMs

            // Only switch targets if a *different* vehicle holds the center while the locked
            // vehicle has drifted off-center (and never interrupt an in-flight Pass 1 scan).
            val lockedInCenter = isInsideLockRetentionZone(box)
            if (!lockedInCenter && !isScanInFlight) {
                val challenger = detections
                    .filter { it !== matched }
                    .firstOrNull { isInsideAcquireZone(it.normalizedVehicleBox) }
                if (challenger != null) {
                    val since = track.challengerSinceMs ?: nowMs.also { track.challengerSinceMs = it }
                    if (nowMs - since >= challengerTakeoverMs) {
                        return unlockTrack(track.id, nowMs, detections)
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
                    (elapsedSinceLast >= MIN_ANGLE_INTERVAL_MS && (aspectShift >= ASPECT_SHIFT_THRESHOLD || areaShift >= AREA_SHIFT_THRESHOLD)) ||
                        elapsedSinceLast >= FALLBACK_PAN_ANGLE_INTERVAL_MS

                if (meaningfulAngleChange) {
                    captureAngle = true
                    recordAngleAnchor(track, box, nowMs)
                }
            }

            return TrackerStepResult(
                activeTrackId = track.id,
                smoothedBox = track.smoothedBox,
                matchedDetection = matched,
                isLocked = true,
                isAcquiring = false,
                isOccluded = false,
                triggerPass1 = triggerPass1,
                captureNewAngleSample = captureAngle,
                unlockedPreviousTrackId = null,
                frameMotionDelta = motionDelta
            )
        }

        // Temporarily missed detection (camera shake / motion blur / brief occlusion):
        // hold lock cleanly through the grace window (extended while Pass 1 scan is in flight).
        val effectiveGraceMs = if (isScanInFlight) inFlightOcclusionGraceMs else occlusionGraceMs
        val missingForMs = nowMs - track.lastSeenMs
        if (missingForMs <= effectiveGraceMs) {
            // Decay velocity gently while coasting through brief occlusion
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
                unlockedPreviousTrackId = null
            )
        }

        return unlockTrack(track.id, nowMs, detections)
    }

    private fun unlockTrack(
        previousId: Long,
        nowMs: Long,
        detections: List<LocalCropSelection>
    ): TrackerStepResult {
        activeTrack = null
        acquiringCandidate = null
        lastUnlockMs = nowMs

        val centered = detections.firstOrNull { isInsideAcquireZone(it.normalizedVehicleBox) }
        if (centered != null) {
            acquiringCandidate = AcquiringCandidate(
                box = centered.normalizedVehicleBox,
                firstSeenMs = nowMs,
                lastSeenMs = nowMs,
                frameCount = 1
            )
        }

        return TrackerStepResult(
            activeTrackId = null,
            smoothedBox = centered?.normalizedVehicleBox,
            matchedDetection = centered,
            isLocked = false,
            isAcquiring = centered != null,
            isOccluded = false,
            triggerPass1 = false,
            captureNewAngleSample = false,
            unlockedPreviousTrackId = previousId
        )
    }

    private fun updateAcquiring(
        detections: List<LocalCropSelection>,
        nowMs: Long
    ): TrackerStepResult {
        val centered = detections.firstOrNull { isInsideAcquireZone(it.normalizedVehicleBox) }
        if (centered == null) {
            val prev = acquiringCandidate
            if (prev != null && nowMs - prev.lastSeenMs > ACQUIRE_MISS_RESET_MS) {
                acquiringCandidate = null
            }
            return TrackerStepResult(
                activeTrackId = null,
                smoothedBox = acquiringCandidate?.box,
                matchedDetection = null,
                isLocked = false,
                isAcquiring = acquiringCandidate != null,
                isOccluded = false,
                triggerPass1 = false,
                captureNewAngleSample = false,
                unlockedPreviousTrackId = null
            )
        }

        val box = centered.normalizedVehicleBox
        val existing = acquiringCandidate
        val candidate = if (existing != null && isSpatiallyContinuous(existing.box, box, isSoloCandidate = detections.size == 1)) {
            existing.box = adaptiveSmoothBox(existing.box, box)
            existing.lastSeenMs = nowMs
            existing.frameCount += 1
            existing
        } else {
            AcquiringCandidate(
                box = box,
                firstSeenMs = nowMs,
                lastSeenMs = nowMs,
                frameCount = 1
            ).also { acquiringCandidate = it }
        }

        val heldLongEnough = (nowMs - candidate.firstSeenMs) >= acquireHoldMs && candidate.frameCount >= 2
        val cooldownElapsed = lastUnlockMs == Long.MIN_VALUE || (nowMs - lastUnlockMs) >= switchCooldownMs

        if (heldLongEnough && cooldownElapsed) {
            val newId = nextTrackId++
            val newTrack = ActiveTrack(
                id = newId,
                rawBox = box,
                smoothedBox = candidate.box,
                lastSeenMs = nowMs,
                pass1Triggered = true
            )
            recordAngleAnchor(newTrack, box, nowMs)
            activeTrack = newTrack
            acquiringCandidate = null

            return TrackerStepResult(
                activeTrackId = newId,
                smoothedBox = newTrack.smoothedBox,
                matchedDetection = centered,
                isLocked = true,
                isAcquiring = false,
                isOccluded = false,
                triggerPass1 = true,
                captureNewAngleSample = false,
                unlockedPreviousTrackId = null
            )
        }

        return TrackerStepResult(
            activeTrackId = null,
            smoothedBox = candidate.box,
            matchedDetection = centered,
            isLocked = false,
            isAcquiring = true,
            isOccluded = false,
            triggerPass1 = false,
            captureNewAngleSample = false,
            unlockedPreviousTrackId = null
        )
    }

    private fun recordAngleAnchor(track: ActiveTrack, box: NormalizedBoundingBox, nowMs: Long) {
        track.lastAngleSampleMs = nowMs
        track.lastAngleAspectRatio = boxAspectRatio(box)
        track.lastAngleArea = boxAreaFraction(box)
        track.angleSamplesCaptured += 1
    }

    private fun updateVelocity(track: ActiveTrack, newBox: NormalizedBoundingBox, dtMs: Long) {
        val oldCx = (track.rawBox.xmin + track.rawBox.xmax) / 2f
        val oldCy = (track.rawBox.ymin + track.rawBox.ymax) / 2f
        val newCx = (newBox.xmin + newBox.xmax) / 2f
        val newCy = (newBox.ymin + newBox.ymax) / 2f
        val instVx = ((newCx - oldCx) / dtMs).coerceIn(-1.5f, 1.5f)
        val instVy = ((newCy - oldCy) / dtMs).coerceIn(-1.5f, 1.5f)
        track.velocityXPerMs = track.velocityXPerMs * 0.55f + instVx * 0.45f
        track.velocityYPerMs = track.velocityYPerMs * 0.55f + instVy * 0.45f
    }

    private fun predictBox(track: ActiveTrack, dtMs: Long): NormalizedBoundingBox {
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

    private fun findBestSpatialMatch(
        referenceBox: NormalizedBoundingBox,
        predictedBox: NormalizedBoundingBox,
        detections: List<LocalCropSelection>
    ): LocalCropSelection? {
        val isSolo = detections.size == 1
        var bestMatch: LocalCropSelection? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (candidate in detections) {
            val box = candidate.normalizedVehicleBox
            val matchesRef = isSpatiallyContinuous(referenceBox, box, isSoloCandidate = isSolo)
            val matchesPred = isSpatiallyContinuous(predictedBox, box, isSoloCandidate = isSolo)
            if (!matchesRef && !matchesPred) continue

            val iou = max(computeIoU(referenceBox, box), computeIoU(predictedBox, box))
            val dist = min(centroidDistance(referenceBox, box), centroidDistance(predictedBox, box))
            val similarity = iou * 2.0f - dist
            if (similarity > bestScore) {
                bestScore = similarity
                bestMatch = candidate
            }
        }
        return bestMatch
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
        const val CHALLENGER_TAKEOVER_MS: Long = 650L
        const val MAX_ANGLE_SAMPLES: Int = 3

        private const val ACQUIRE_MISS_RESET_MS: Long = 450L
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
