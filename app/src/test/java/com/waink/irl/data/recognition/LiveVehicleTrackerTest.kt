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
}
