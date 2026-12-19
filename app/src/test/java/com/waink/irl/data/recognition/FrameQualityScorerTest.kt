package com.waink.irl.data.recognition

import com.waink.irl.domain.model.NormalizedBoundingBox
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameQualityScorerTest {

    @Test
    fun laplacianSharpness_separatesBlurrySoftAndSharpWithoutPrematureSaturation() {
        val cols = 16
        val rows = 16

        // Flat/blurry uniform gray patch
        val blurry = FloatArray(cols * rows) { 128f }
        val blurryScore = FrameQualityScorer.computeLaplacianSharpness(blurry, cols, rows)

        // Soft / slightly out-of-focus edges (moderate contrast steps)
        val soft = FloatArray(cols * rows) { idx ->
            val r = idx / cols
            val c = idx % cols
            if ((r + c) % 2 == 0) 148f else 108f
        }
        val softScore = FrameQualityScorer.computeLaplacianSharpness(soft, cols, rows)

        // Crisp in-focus high-contrast edges
        val sharp = FloatArray(cols * rows) { idx ->
            val r = idx / cols
            val c = idx % cols
            if ((r + c) % 2 == 0) 235f else 20f
        }
        val sharpScore = FrameQualityScorer.computeLaplacianSharpness(sharp, cols, rows)

        assertTrue("Expected soft ($softScore) > blurry ($blurryScore)", softScore > blurryScore + 0.2f)
        assertTrue("Expected sharp ($sharpScore) > soft ($softScore)", sharpScore > softScore + 0.1f)
    }

    @Test
    fun compositeScore_penalizesFramesCapturedDuringCameraShake() {
        val steady = FrameQualityScorer.compositeScore(
            sharpness = 0.75f,
            framing = 0.85f,
            detectorScore = 0.85f,
            frameMotionDelta = 0.005f
        )
        val shaken = FrameQualityScorer.compositeScore(
            sharpness = 0.75f,
            framing = 0.85f,
            detectorScore = 0.85f,
            frameMotionDelta = 0.14f
        )
        assertTrue("Expected steady ($steady) > shaken ($shaken)", steady > shaken + 0.3f)
    }

    @Test
    fun framingScore_prefersCenteredUnclippedVehicleOverEdgeClippedOrTinyBox() {
        val idealCentered = NormalizedBoundingBox(ymin = 250, xmin = 200, ymax = 700, xmax = 800)
        val edgeClipped = NormalizedBoundingBox(ymin = 250, xmin = 0, ymax = 700, xmax = 500)
        val tinyCorner = NormalizedBoundingBox(ymin = 40, xmin = 40, ymax = 120, xmax = 120)

        val idealScore = FrameQualityScorer.scoreFraming(idealCentered)
        val clippedScore = FrameQualityScorer.scoreFraming(edgeClipped)
        val tinyScore = FrameQualityScorer.scoreFraming(tinyCorner)

        assertTrue(idealScore > clippedScore)
        assertTrue(idealScore > tinyScore)
    }

    @Test
    fun compositeScore_sharpZoomedFrameOutscoresDistantCrop() {
        val distant1xRes = FrameQualityScorer.scoreResolution(CropRect(400, 300, 180, 120))
        val zoomed2xRes = FrameQualityScorer.scoreResolution(CropRect(200, 150, 640, 440))
        assertTrue("Expected zoomed resolution ($zoomed2xRes) > distant ($distant1xRes)", zoomed2xRes > distant1xRes + 0.25f)

        val distant1x = FrameQualityScorer.compositeScore(
            sharpness = 0.70f,
            framing = 0.62f,
            detectorScore = 0.80f,
            resolutionScore = distant1xRes
        )
        val sharpZoomed2x = FrameQualityScorer.compositeScore(
            sharpness = 0.62f,
            framing = 0.88f,
            detectorScore = 0.88f,
            resolutionScore = zoomed2xRes
        )

        // Sharp zoomed frame must beat distant 1× crop by more than the Garage upgrade threshold (1.06×)
        assertTrue(
            "Expected sharp zoomed ($sharpZoomed2x) > distant 1× * 1.06 (${distant1x * 1.06f})",
            sharpZoomed2x > distant1x * 1.06f
        )
    }

    @Test
    fun compositeScore_blurryZoomedFrameNeverBeatsSharpDistantCrop() {
        val distant1xRes = FrameQualityScorer.scoreResolution(CropRect(400, 300, 180, 120))
        val zoomed5xRes = FrameQualityScorer.scoreResolution(CropRect(100, 100, 820, 560))

        val sharpDistant1x = FrameQualityScorer.compositeScore(
            sharpness = 0.68f,
            framing = 0.55f,
            detectorScore = 0.78f,
            resolutionScore = distant1xRes
        )
        val outOfFocusZoomed = FrameQualityScorer.compositeScore(
            sharpness = 0.14f,
            framing = 0.96f,
            detectorScore = 0.90f,
            resolutionScore = zoomed5xRes
        )

        assertTrue(
            "Expected sharp 1× ($sharpDistant1x) > blurry zoomed ($outOfFocusZoomed)",
            sharpDistant1x > outOfFocusZoomed + 0.15f
        )
    }
}
