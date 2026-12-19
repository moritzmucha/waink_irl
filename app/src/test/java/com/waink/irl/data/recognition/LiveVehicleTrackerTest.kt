package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVehicleTrackerTest {

    private fun det(
        ymin: Int,
        xmin: Int,
        ymax: Int,
        xmax: Int,
        label: String = "car",
        score: Float = 0.85f
    ) = LocalCropSelection(
        cropRect = CropRect(xmin, ymin, (xmax - xmin).coerceAtLeast(1), (ymax - ymin).coerceAtLeast(1)),
        normalizedVehicleBox = NormalizedBoundingBox(ymin, xmin, ymax, xmax),
        label = label,
        score = score
    )

    @Test
    fun continuity_ignoresCocoClassFlickerAndKeepsSameTrackId() {
        val tracker = LiveVehicleTracker()

        val s1 = tracker.update(listOf(det(300, 300, 650, 700, label = "car")), nowMs = 0L)
        assertTrue(s1.isAcquiring)
        assertFalse(s1.isLocked)

        val s2 = tracker.update(listOf(det(305, 305, 655, 705, label = "truck")), nowMs = 320L)
        assertTrue(s2.isLocked)
        assertTrue(s2.triggerPass1)
        val initialTrackId = s2.activeTrackId
        assertNotNull(initialTrackId)

        val s3 = tracker.update(listOf(det(310, 310, 660, 710, label = "bus")), nowMs = 420L)
        val s4 = tracker.update(listOf(det(308, 304, 658, 704, label = "car")), nowMs = 520L)

        assertTrue(s3.isLocked)
        assertFalse(s3.triggerPass1)
        assertEquals(initialTrackId, s3.activeTrackId)

        assertTrue(s4.isLocked)
        assertFalse(s4.triggerPass1)
        assertEquals(initialTrackId, s4.activeTrackId)
    }

    @Test
    fun soloVehicle_staysLockedEvenWhenMovedFarOffCenterOrShaken() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 300L)
        val trackId = locked.activeTrackId!!

        // Fast shake / jump far toward the right edge (still only car in shot) -> stays locked
        val shakenRight = tracker.update(listOf(det(320, 620, 660, 970)), nowMs = 380L)
        assertTrue(shakenRight.isLocked)
        assertEquals(trackId, shakenRight.activeTrackId)

        // Remains far off-center for several seconds as the sole vehicle -> never dropped
        val stillOffCenter = tracker.update(listOf(det(600, 650, 940, 980)), nowMs = 2_500L)
        assertTrue(stillOffCenter.isLocked)
        assertEquals(trackId, stillOffCenter.activeTrackId)
    }

    @Test
    fun inFlightScan_usesExtendedGraceWindowToSurviveCameraShake() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 300L)
        val trackId = locked.activeTrackId!!

        // 1500ms of complete motion blur while Pass 1 scan is in-flight (< 2000ms grace) -> stays locked!
        val duringShake = tracker.update(emptyList(), nowMs = 1_800L, isScanInFlight = true)
        assertTrue(duringShake.isLocked)
        assertTrue(duringShake.isOccluded)
        assertEquals(trackId, duringShake.activeTrackId)

        // Vehicle reappears after shake -> resumes seamlessly
        val recovered = tracker.update(listOf(det(310, 320, 660, 720)), nowMs = 1_900L, isScanInFlight = true)
        assertTrue(recovered.isLocked)
        assertFalse(recovered.isOccluded)
        assertEquals(trackId, recovered.activeTrackId)
    }

    @Test
    fun occlusionGraceWindow_holdsLockBrieflyAndUnlocksAfterGraceWithCooldown() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 300L)
        val trackId = locked.activeTrackId!!

        // Missing for 900ms (< 1200ms grace) -> still locked
        val occluded = tracker.update(emptyList(), nowMs = 1_200L)
        assertTrue(occluded.isLocked)
        assertTrue(occluded.isOccluded)
        assertEquals(trackId, occluded.activeTrackId)

        // Reappears within grace -> resumes same track without Pass 1 re-trigger
        val resumed = tracker.update(listOf(det(305, 305, 655, 705)), nowMs = 1_300L)
        assertTrue(resumed.isLocked)
        assertFalse(resumed.isOccluded)
        assertFalse(resumed.triggerPass1)
        assertEquals(trackId, resumed.activeTrackId)

        // Missing past 1200ms grace -> unlocks cleanly
        val unlocked = tracker.update(emptyList(), nowMs = 2_600L)
        assertFalse(unlocked.isLocked)
        assertEquals(trackId, unlocked.unlockedPreviousTrackId)

        // New centered vehicle during 1500ms switch cooldown stays in acquiring (does NOT trigger Pass 1 yet)
        tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 2_700L)
        val duringCooldown = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 3_200L)
        assertFalse(duringCooldown.isLocked)
        assertTrue(duringCooldown.isAcquiring)
        assertFalse(duringCooldown.triggerPass1)

        // Once cooldown elapses (>= 2600 + 1500 = 4100ms), locks onto new track ID and triggers Pass 1
        val afterCooldown = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 4_200L)
        assertTrue(afterCooldown.isLocked)
        assertTrue(afterCooldown.triggerPass1)
        assertNotEquals(trackId, afterCooldown.activeTrackId)
    }

    @Test
    fun challengerVehicle_takesOverCenterWhenOldVehicleDriftsOffCenter() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 300, 650, 700)), nowMs = 300L)
        val oldId = locked.activeTrackId!!

        // Pan camera right: old car glides smoothly left while a new car enters from the right
        tracker.update(listOf(det(305, 160, 645, 500), det(300, 660, 650, 980)), nowMs = 420L)
        val oldLeft = det(310, 20, 640, 240)
        val newCenter = det(300, 350, 650, 700)

        val firstChallenger = tracker.update(listOf(newCenter, oldLeft), nowMs = 600L)
        assertTrue(firstChallenger.isLocked)
        assertEquals(oldId, firstChallenger.activeTrackId)

        // After >= 650ms with challenger holding center -> unlocks old track cleanly
        val takeover = tracker.update(listOf(newCenter, oldLeft), nowMs = 1_300L)
        assertFalse(takeover.isLocked)
        assertEquals(oldId, takeover.unlockedPreviousTrackId)
    }

    @Test
    fun angleDiversity_triggersExtraSampleOnMeaningfulAspectShiftUpToMax() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 350, 650, 700)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 350, 650, 700)), nowMs = 300L)
        assertTrue(locked.triggerPass1)

        val tooSoon = tracker.update(listOf(det(320, 220, 620, 780)), nowMs = 800L)
        assertFalse(tooSoon.captureNewAngleSample)

        val sideAngle = tracker.update(listOf(det(320, 220, 620, 780)), nowMs = 1300L)
        assertTrue(sideAngle.captureNewAngleSample)

        val thirdAngle = tracker.update(listOf(det(280, 330, 680, 690)), nowMs = 2400L)
        assertTrue(thirdAngle.captureNewAngleSample)

        val capped = tracker.update(listOf(det(330, 180, 610, 820)), nowMs = 5000L)
        assertFalse(capped.captureNewAngleSample)
    }

    @Test
    fun offCenterVehicle_isIgnoredForInitialAcquisition() {
        val tracker = LiveVehicleTracker()
        val cornerCar = det(20, 20, 160, 160)
        val s1 = tracker.update(listOf(cornerCar), nowMs = 0L)
        val s2 = tracker.update(listOf(cornerCar), nowMs = 500L)
        assertNull(s1.activeTrackId)
        assertFalse(s1.isAcquiring)
        assertNull(s2.activeTrackId)
        assertFalse(s2.isLocked)
    }

    @Test
    fun panningAcrossTwoVehicles_tracksEachSeparatelyAndNeverHijacksFirstTrack() {
        val tracker = LiveVehicleTracker()

        // Acquire & lock Car A in the center -> Track #1
        tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 0L)
        val lockedA = tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 300L)
        assertTrue(lockedA.isLocked)
        val trackAId = lockedA.activeTrackId!!

        // Pan right: Car A glides left while Car B enters from the right
        val frameBoth1 = tracker.update(
            listOf(det(300, 180, 650, 520), det(300, 640, 650, 960)),
            nowMs = 450L
        )
        assertEquals(trackAId, frameBoth1.activeTrackId)

        val frameBoth2 = tracker.update(
            listOf(det(300, 40, 650, 340), det(300, 440, 650, 780)),
            nowMs = 600L
        )
        assertEquals(trackAId, frameBoth2.activeTrackId)

        // Car A exits completely off the left edge; ONLY Car B remains in center.
        // Because MOT tracked Car B separately, Car B must NOT hijack Track #1 or trigger Pass 2!
        val onlyCarB = tracker.update(
            listOf(det(300, 340, 650, 680)),
            nowMs = 750L
        )
        assertTrue(onlyCarB.isLocked)
        assertTrue(onlyCarB.isOccluded)
        assertNull(onlyCarB.matchedDetection)
        assertFalse(onlyCarB.captureNewAngleSample)
        assertEquals(trackAId, onlyCarB.activeTrackId)

        // Keeping Car B centered for >= 650ms (750 + 650 = 1400ms) triggers challenger takeover
        // and unlocks Track #1 cleanly so Car B can acquire as its own track
        val handoff = tracker.update(
            listOf(det(300, 340, 650, 680)),
            nowMs = 1_450L
        )
        assertFalse(handoff.isLocked)
        assertEquals(trackAId, handoff.unlockedPreviousTrackId)
        assertTrue(handoff.isAcquiring)
    }

    @Test
    fun reattachmentAfterOcclusionGapOrLargeJump_flagsAppearanceVerification() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 0L)
        val locked = tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 300L)
        assertFalse(locked.requiresAppearanceVerification)

        // Normal smooth frame (40ms later, small motion) -> no verification overhead needed
        val smooth = tracker.update(listOf(det(304, 324, 654, 684)), nowMs = 340L)
        assertFalse(smooth.requiresAppearanceVerification)

        // Occlusion gap >= 150ms -> re-attachment flags on-demand appearance verification
        tracker.update(emptyList(), nowMs = 450L)
        val reattached = tracker.update(listOf(det(308, 328, 658, 688)), nowMs = 560L)
        assertTrue(reattached.isLocked)
        assertTrue(reattached.requiresAppearanceVerification)

        // Single-frame large jump (e.g. fast whip-pan) -> also flags appearance verification
        val jumped = tracker.update(listOf(det(310, 620, 660, 960)), nowMs = 600L)
        assertTrue(jumped.isLocked)
        assertTrue(jumped.requiresAppearanceVerification)
    }

    @Test
    fun rejectActiveTrackAsDifferentVehicle_dropsOldTrackAndAcquiresNewCarWithoutLongCooldown() {
        val tracker = LiveVehicleTracker()

        tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 0L)
        val lockedA = tracker.update(listOf(det(300, 320, 650, 680)), nowMs = 300L)
        val oldId = lockedA.activeTrackId!!

        // Appearance gate says this crop is a different car -> split cleanly
        val newCarBox = det(310, 330, 660, 690)
        val droppedId = tracker.rejectActiveTrackAsDifferentVehicle(
            replacementBox = newCarBox.normalizedVehicleBox,
            nowMs = 600L
        )
        assertEquals(oldId, droppedId)

        // Holding the new car for acquireHoldMs locks immediately onto a fresh track ID
        val lockedB = tracker.update(listOf(newCarBox), nowMs = 900L)
        assertTrue(lockedB.isLocked)
        assertTrue(lockedB.triggerPass1)
        assertNotEquals(oldId, lockedB.activeTrackId)
    }

    @Test
    fun cancelActiveLock_usesShortCooldownAndDoesNotPermanentlyBanVehicle() {
        val tracker = LiveVehicleTracker()
        val carA = det(300, 320, 650, 680)

        tracker.update(listOf(carA), nowMs = 0L)
        val locked = tracker.update(listOf(carA), nowMs = 300L)
        val oldId = locked.activeTrackId!!

        // User taps Cancel Lock-On at t=500ms
        val cancelledId = tracker.cancelActiveLock(nowMs = 500L)
        assertEquals(oldId, cancelledId)

        // During the brief 380ms cooldown (e.g. t=700ms), HUD stays clean and does not re-acquire
        val duringPause = tracker.update(listOf(carA), nowMs = 700L)
        assertFalse(duringPause.isLocked)
        assertFalse(duringPause.isAcquiring)
        assertNull(duringPause.smoothedBox)

        // Right after 380ms cooldown (t=900ms), the car is NOT banned — it begins acquiring cleanly
        val afterPause1 = tracker.update(listOf(carA), nowMs = 900L)
        assertFalse(afterPause1.isLocked)
        assertTrue(afterPause1.isAcquiring)

        // After acquireHoldMs (260ms) -> locks cleanly onto a fresh track ID
        val relocked = tracker.update(listOf(carA), nowMs = 1_200L)
        assertTrue(relocked.isLocked)
        assertTrue(relocked.triggerPass1)
        assertNotEquals(oldId, relocked.activeTrackId)
    }

    @Test
    fun selectTrackAtPoint_handlesEmptySpaceActiveCarAndSmartSwitchToBackgroundCar() {
        val tracker = LiveVehicleTracker()
        val carA = det(300, 320, 650, 660) // centered
        val carB = det(320, 740, 640, 970) // off-center right

        // Lock onto centered Car A while Car B is silently tracked on the right
        tracker.update(listOf(carA, carB), nowMs = 0L)
        val lockedA = tracker.update(listOf(carA, carB), nowMs = 300L)
        assertTrue(lockedA.isLocked)
        val trackAId = lockedA.activeTrackId!!

        // 1. Tap empty space -> NoVehicleAtPoint (naive tap-to-focus only)
        assertEquals(
            TapSelectResult.NoVehicleAtPoint,
            tracker.selectTrackAtPoint(normX = 80, normY = 80, nowMs = 400L)
        )

        // 2. Tap already-locked Car A -> AlreadyActive (refocus without dropping lock)
        assertEquals(
            TapSelectResult.AlreadyActive(trackAId),
            tracker.selectTrackAtPoint(normX = 490, normY = 475, nowMs = 420L)
        )

        // 3. Tap silently tracked Car B -> immediate smart lock switch with zero cooldown
        val switched = tracker.selectTrackAtPoint(normX = 850, normY = 480, nowMs = 450L)
        assertTrue(switched is TapSelectResult.SwitchedTrack)
        val switchedTrack = switched as TapSelectResult.SwitchedTrack
        assertEquals(trackAId, switchedTrack.previousTrackId)
        assertNotEquals(trackAId, switchedTrack.newTrackId)

        // Next frame immediately triggers Pass 1 on Car B
        val nextFrame = tracker.update(listOf(carA, carB), nowMs = 490L)
        assertTrue(nextFrame.isLocked)
        assertTrue(nextFrame.triggerPass1)
        assertEquals(switchedTrack.newTrackId, nextFrame.activeTrackId)

        // Car A sitting in the center does NOT immediately hijack Car B during manual-select grace
        val heldDuringGrace = tracker.update(listOf(carA, carB), nowMs = 1_400L)
        assertTrue(heldDuringGrace.isLocked)
        assertEquals(switchedTrack.newTrackId, heldDuringGrace.activeTrackId)
    }

    @Test
    fun lensSwitchDuringCompletedTrack_preservesTrackReattachesAcrossZoomJumpAndFlagsVerification() {
        val tracker = LiveVehicleTracker()
        val small1xCar = det(380, 400, 560, 600) // small distant 1× car
        val largeZoomedCar = det(150, 150, 850, 850) // zoomed 5× car (area jump > 10×, IoU < 0.08)

        tracker.update(listOf(small1xCar), nowMs = 0L)
        val locked = tracker.update(listOf(small1xCar), nowMs = 300L)
        assertTrue(locked.isLocked)
        val trackId = locked.activeTrackId!!

        // User switches lens after 1× Pass 1 already ran (preserving 1× result)
        tracker.notifyLensOrZoomChanged(nowMs = 500L, resetUnfinishedPass1 = false)

        // During 300ms settle window: track stays locked, isLensSettling=true, no premature triggers
        val settling = tracker.update(listOf(largeZoomedCar), nowMs = 650L)
        assertTrue(settling.isLocked)
        assertTrue(settling.isLensSettling)
        assertEquals(trackId, settling.activeTrackId)
        assertFalse(settling.triggerPass1)
        assertFalse(settling.captureNewAngleSample)

        // Right after 300ms settle: re-attaches across the large zoom scale jump, flags
        // MobileNetV3 appearance verification, and requests a zoomed angle sample for refinement
        val settled = tracker.update(listOf(largeZoomedCar), nowMs = 850L)
        assertTrue(settled.isLocked)
        assertFalse(settled.isLensSettling)
        assertEquals(trackId, settled.activeTrackId)
        assertTrue(settled.requiresAppearanceVerification)
        assertTrue(settled.captureNewAngleSample)
    }

    @Test
    fun lensSwitchWhilePass1InFlight_cancelsPrematurePass1AndFiresFreshPass1AfterSettle() {
        val tracker = LiveVehicleTracker()
        val car1x = det(360, 380, 580, 620)
        val car2x = det(220, 220, 760, 780)

        tracker.update(listOf(car1x), nowMs = 0L)
        val initialPass1 = tracker.update(listOf(car1x), nowMs = 300L)
        assertTrue(initialPass1.triggerPass1)
        val trackId = initialPass1.activeTrackId!!

        // User switches to 2× while premature 1× Pass 1 was still in-flight
        tracker.notifyLensOrZoomChanged(nowMs = 400L, resetUnfinishedPass1 = true)

        val settling = tracker.update(listOf(car2x), nowMs = 550L)
        assertTrue(settling.isLensSettling)
        assertFalse(settling.triggerPass1)

        // After 300ms optics settle -> launches clean Pass 1 at 2× zoom on the same track
        val freshPass1 = tracker.update(listOf(car2x), nowMs = 750L)
        assertTrue(freshPass1.isLocked)
        assertFalse(freshPass1.isLensSettling)
        assertTrue(freshPass1.triggerPass1)
        assertEquals(trackId, freshPass1.activeTrackId)
    }
}
